import express, { type Request, type Response, type NextFunction } from "express";
import cors from "cors";
import { createHmac, randomUUID, timingSafeEqual } from "node:crypto";
import { config } from "./config.js";
import { db } from "./db.js";
import { adminRoutes, isAdminSessionToken } from "./modules/billing/adminRoutes.js";
import { billingRoutes } from "./modules/billing/routes.js";
import { authRoutes } from "./modules/auth/routes.js";
import { dashboardRoutes } from "./modules/dashboard/routes.js";

const app = express();
// The API is bound to loopback behind the host's local HTTPS reverse proxy.
// Trust only loopback proxies so login throttling sees forwarded client IPs.
app.set("trust proxy", "loopback");
for (const page of ["privacy", "delete-account"]) { app.get("/" + page, (_req, res) => res.sendFile(page + ".html", { root: "public" })); }
const desktopOrigins = new Set(["http://localhost:5173", "http://127.0.0.1:5173"]);
app.use(cors({ origin(origin, callback) {
  if (!origin || origin === "null" || desktopOrigins.has(origin)) return callback(null, true);
  return callback(new Error("Origin is not allowed"));
} }));
app.use(express.json({ limit: "1mb", verify(req, _res, buf) { (req as Request & { rawBody?: Buffer }).rawBody = Buffer.from(buf); } }));
const requireDevice = (req: Request, res: Response, next: NextFunction) => {
  const supplied = (req.header("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const matches = (expected: string) => {
    if (!expected) return false;
    const a = Buffer.from(supplied); const b = Buffer.from(expected);
    return a.length === b.length && timingSafeEqual(a, b);
  };
  // The desktop admin session may also read the operator dashboard endpoints.
  if (!matches(config.DEVICE_API_TOKEN) && !matches(config.ADMIN_API_TOKEN) && !isAdminSessionToken(supplied)) return res.status(401).json({ error: "unauthorized" });
  next();
};
const getSetting = (key: string, fallback = "") => (db.prepare("SELECT value FROM app_settings WHERE key=?").get(key) as {value:string}|undefined)?.value ?? fallback;
const setSetting = db.prepare("INSERT INTO app_settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value");
async function attemptCloudMessage(callId: string) {
  try {
    // This product uses Android's personally installed WhatsApp client; the pilot
    // Cloud API sender is intentionally disabled to prevent a second, unmetered path.
    if (getSetting("provider") === "cloud") return;
    const call=db.prepare("SELECT * FROM calls WHERE id=?").get(callId) as any;
    if (!call || getSetting("messaging_enabled")!=="true" || getSetting("provider")!=="cloud") return;
    if (call.status!=="missed" && !(call.status==="answered"&&getSetting("answered_enabled")==="true")) return;
    if (!call.caller_number || !/^\+[1-9]\d{7,14}$/.test(call.caller_number)) return;
    const contact=db.prepare("SELECT excluded FROM contacts WHERE phone=?").get(call.caller_number) as {excluded:number}|undefined;
    if (contact?.excluded) return;
    if (!(db.prepare("SELECT consented FROM consent_records WHERE phone=?").get(call.caller_number) as any)?.consented) return;
    if (!config.WHATSAPP_ACCESS_TOKEN||!config.WHATSAPP_PHONE_NUMBER_ID) return;
    const template=db.prepare("SELECT * FROM message_templates WHERE id=? AND enabled=1").get(call.status==="missed"?"missed":"answered") as any;
    if (!template?.provider_template_name || db.prepare("SELECT id FROM messages WHERE call_id=?").get(call.id)) return;
    if ((db.prepare("SELECT COUNT(*) AS count FROM messages WHERE date(created_at)=date('now')").get() as any).count>=Number(getSetting("daily_limit","20"))) return;
    const cooldown=Number(getSetting("cooldown_hours","24"));
    if (cooldown>0 && db.prepare("SELECT id FROM messages WHERE recipient=? AND created_at>=datetime('now',?) LIMIT 1").get(call.caller_number,`-${cooldown} hours`)) return;
    const id=randomUUID();
    db.prepare("INSERT INTO messages(id,call_id,recipient,body,provider,status) VALUES(?,?,?,?,?,'queued')").run(id,call.id,call.caller_number,template.body,"whatsapp_cloud");
    const url=`https://graph.facebook.com/${config.WHATSAPP_API_VERSION}/${config.WHATSAPP_PHONE_NUMBER_ID}/messages`;
    const response=await fetch(url,{method:"POST",headers:{Authorization:`Bearer ${config.WHATSAPP_ACCESS_TOKEN}`,"Content-Type":"application/json"},body:JSON.stringify({messaging_product:"whatsapp",to:call.caller_number,type:"template",template:{name:template.provider_template_name,language:{code:config.WHATSAPP_TEMPLATE_LANGUAGE}}})});
    const payload=await response.json() as any;
    if (!response.ok) throw new Error(payload.error?.message??`Meta API HTTP ${response.status}`);
    db.prepare("UPDATE messages SET status='sent',provider_message_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?").run(payload.messages?.[0]?.id??null,id);
  } catch (error) { console.error(JSON.stringify({event:"cloud_message_attempt_failed",callId,error:String(error)})); }
}

app.get("/health", (_req, res) => res.json({ ok: true, service: "CallConnect AI", version: "0.1.0" }));
app.use("/api/auth", authRoutes);
app.use("/api/dashboard", dashboardRoutes);
app.use("/api/billing", billingRoutes);
app.use("/api/admin", adminRoutes);
app.get("/api/calls", requireDevice, (_req, res) => {
  const rows = db.prepare(`SELECT c.*, m.status AS message_status, m.error AS message_error FROM calls c LEFT JOIN messages m ON m.call_id=c.id ORDER BY c.occurred_at DESC LIMIT 1000`).all();
  res.json(rows);
});
app.post("/api/calls/sync", requireDevice, (req, res) => {
  const { deviceId = "android-primary", calls } = req.body ?? {};
  if (!Array.isArray(calls) || calls.length > 500) return res.status(400).json({ error: "calls must be an array of at most 500 events" });
  const insert = db.prepare(`INSERT INTO calls(id,device_id,caller_number,status,occurred_at,ended_at,processing_status) VALUES(@id,@deviceId,@callerNumber,@status,@occurredAt,@endedAt,'pending') ON CONFLICT(id) DO UPDATE SET status=excluded.status, ended_at=excluded.ended_at`);
  const sync = db.transaction((items: unknown[]) => {
    let count = 0;
    for (const raw of items) {
      if (!raw || typeof raw !== "object") continue;
      const c = raw as Record<string, unknown>;
      if (typeof c.id !== "string" || typeof c.status !== "string" || typeof c.occurredAt !== "string") continue;
      if (!/^(incoming|answered|missed|rejected|unknown)$/.test(c.status)) continue;
      insert.run({ id:c.id, deviceId:String(deviceId), callerNumber:typeof c.callerNumber==="string"?c.callerNumber:null, status:c.status, occurredAt:c.occurredAt, endedAt:typeof c.endedAt==="string"?c.endedAt:null }); count++;
    }
    db.prepare("UPDATE devices SET last_seen_at=CURRENT_TIMESTAMP WHERE id=?").run(String(deviceId));
    db.prepare("INSERT INTO sync_logs(id,device_id,direction,status,details) VALUES(?,?,?,'ok',?)").run(randomUUID(),String(deviceId),'android_to_backend',JSON.stringify({count}));
    return count;
  });
  const accepted=sync(calls);
  res.json({ accepted });
  for (const item of calls) {
    const c=item as Record<string,unknown>;
    if (typeof c.id==="string" && (c.status==="missed"||c.status==="answered")) setImmediate(()=>void attemptCloudMessage(c.id as string));
  }
});
app.get("/api/devices", requireDevice, (_req,res) => res.json(db.prepare("SELECT * FROM devices").all()));
app.get("/api/contacts", requireDevice, (_req,res) => res.json(db.prepare("SELECT * FROM contacts ORDER BY display_name,phone").all()));
app.put("/api/contacts/:phone", requireDevice, (req,res) => {
  const phone=String(req.params.phone).replace(/[^+\d]/g,"");
  if (!/^\+[1-9]\d{7,14}$/.test(phone)) return res.status(400).json({error:"Use E.164 format, for example +14155552671"});
  if (typeof req.body?.excluded!=="boolean") return res.status(400).json({error:"excluded must be a boolean"});
  db.prepare(`INSERT INTO contacts(id,phone,excluded) VALUES(?,?,?) ON CONFLICT(phone) DO UPDATE SET excluded=excluded.excluded`).run(randomUUID(),phone,req.body.excluded?1:0);
  res.json({ok:true});
});
app.get("/api/settings", requireDevice, (_req,res) => res.json({
  messagingEnabled:getSetting("messaging_enabled","false")==="true", answeredEnabled:getSetting("answered_enabled","false")==="true", provider:getSetting("provider","personal"), dailyLimit:Number(getSetting("daily_limit","20")), cooldownHours:Number(getSetting("cooldown_hours","24")),
  templates:db.prepare("SELECT id,name,call_status AS callStatus,body,provider_template_name AS providerTemplateName,enabled FROM message_templates").all(), cloudApiConfigured:Boolean(config.WHATSAPP_ACCESS_TOKEN&&config.WHATSAPP_PHONE_NUMBER_ID)
}));
app.put("/api/settings", requireDevice, (req,res) => {
  const body=req.body??{};
  if (typeof body.messagingEnabled==="boolean") setSetting.run("messaging_enabled",String(body.messagingEnabled));
  if (typeof body.answeredEnabled==="boolean") setSetting.run("answered_enabled",String(body.answeredEnabled));
  if (["personal","cloud"].includes(body.provider)) setSetting.run("provider",body.provider);
  if (Number.isInteger(body.dailyLimit)&&body.dailyLimit>=1&&body.dailyLimit<=1000) setSetting.run("daily_limit",String(body.dailyLimit));
  if (Number.isInteger(body.cooldownHours)&&body.cooldownHours>=0&&body.cooldownHours<=720) setSetting.run("cooldown_hours",String(body.cooldownHours));
  res.json({ok:true});
});
app.put("/api/templates/:id", requireDevice, (req,res) => {
  const {body,providerTemplateName,enabled}=req.body??{};
  if (typeof body!=="string"||body.length<1||body.length>4096) return res.status(400).json({error:"Message must be 1–4096 characters"});
  db.prepare("UPDATE message_templates SET body=?, provider_template_name=?, enabled=? WHERE id=?").run(body,typeof providerTemplateName==="string"?providerTemplateName:null,enabled===false?0:1,req.params.id);
  res.json({ok:true});
});
app.get("/api/consents", requireDevice, (_req,res)=>res.json(db.prepare("SELECT * FROM consent_records ORDER BY recorded_at DESC").all()));
app.put("/api/consents/:phone", requireDevice, (req,res)=>{
  const phone=String(req.params.phone).replace(/[^+\d]/g,"");
  if (!/^\+[1-9]\d{7,14}$/.test(phone)) return res.status(400).json({error:"Use E.164 format, for example +14155552671"});
  if (typeof req.body?.consented!=="boolean") return res.status(400).json({error:"consented must be true or false"});
  db.prepare(`INSERT INTO consent_records(id,phone,consented,source) VALUES(?,?,?,'android') ON CONFLICT(phone) DO UPDATE SET consented=excluded.consented,source='android',recorded_at=CURRENT_TIMESTAMP`).run(randomUUID(),phone,req.body.consented?1:0);
  res.json({ok:true});
});
app.get("/api/messages", requireDevice, (_req,res)=>res.json(db.prepare("SELECT * FROM messages ORDER BY created_at DESC LIMIT 500").all()));
app.post("/api/messages/process/:callId", requireDevice, async (req,res)=>{
  if (getSetting("provider") === "cloud") return res.status(410).json({error:"Cloud sending is disabled in this release. Use account-authorized Android WhatsApp sending."});
  const call=db.prepare("SELECT * FROM calls WHERE id=?").get(req.params.callId) as any;
  if (!call) return res.status(404).json({error:"call not found"});
  if (call.status!="missed" && !(call.status==="answered"&&getSetting("answered_enabled")==="true")) return res.status(409).json({error:"No rule enabled for this call status"});
  if (getSetting("messaging_enabled")!=="true") return res.status(409).json({error:"Messaging is disabled"});
  const contact=call.caller_number?db.prepare("SELECT excluded FROM contacts WHERE phone=?").get(call.caller_number) as {excluded:number}|undefined:undefined;
  if (!call.caller_number || !/^\+[1-9]\d{7,14}$/.test(call.caller_number)) return res.status(409).json({error:"Caller number is unavailable or not in international format; no number will be guessed"});
  if (contact?.excluded) return res.status(409).json({error:"Caller number is excluded"});
  if (!(db.prepare("SELECT consented FROM consent_records WHERE phone=?").get(call.caller_number) as any)?.consented) return res.status(409).json({error:"Recipient consent is not recorded"});
  const templateId=call.status==="missed"?"missed":"answered";
  const template=db.prepare("SELECT * FROM message_templates WHERE id=?").get(templateId) as any;
  if (!template?.enabled) return res.status(409).json({error:"Message template disabled"});
  const duplicate=db.prepare("SELECT id FROM messages WHERE call_id=?").get(call.id);
  if (duplicate) return res.status(409).json({error:"A message was already created for this call"});
  const dailyCount=(db.prepare("SELECT COUNT(*) AS count FROM messages WHERE date(created_at)=date('now')").get() as any).count as number;
  if (dailyCount>=Number(getSetting("daily_limit","20"))) return res.status(429).json({error:"Daily message limit reached"});
  const cooldown=Number(getSetting("cooldown_hours","24"));
  if (cooldown>0 && db.prepare("SELECT id FROM messages WHERE recipient=? AND created_at>=datetime('now',?) LIMIT 1").get(call.caller_number,`-${cooldown} hours`)) return res.status(429).json({error:"Recipient cooldown is active"});
  if (getSetting("provider")==="personal") {
    const id=randomUUID();
    db.prepare("INSERT INTO messages(id,call_id,recipient,body,provider,status) VALUES(?,?,?,?,?,'handoff')").run(id,call.id,call.caller_number,template.body,"personal_whatsapp");
    return res.json({id,handoffUrl:`https://wa.me/${call.caller_number.replace(/\D/g,"")}?text=${encodeURIComponent(template.body)}`,requiresUserSend:true});
  }
  if (!config.WHATSAPP_ACCESS_TOKEN||!config.WHATSAPP_PHONE_NUMBER_ID) return res.status(503).json({error:"Cloud API credentials are not configured on the backend"});
  if (!template.provider_template_name) return res.status(409).json({error:"Approved Meta template name is not configured"});
  const id=randomUUID(); db.prepare("INSERT INTO messages(id,call_id,recipient,body,provider,status) VALUES(?,?,?,?,?,'queued')").run(id,call.id,call.caller_number,template.body,"whatsapp_cloud");
  try {
    const url=`https://graph.facebook.com/${config.WHATSAPP_API_VERSION}/${config.WHATSAPP_PHONE_NUMBER_ID}/messages`;
    const result=await fetch(url,{method:"POST",headers:{Authorization:`Bearer ${config.WHATSAPP_ACCESS_TOKEN}`,"Content-Type":"application/json"},body:JSON.stringify({messaging_product:"whatsapp",to:call.caller_number,type:"template",template:{name:template.provider_template_name,language:{code:config.WHATSAPP_TEMPLATE_LANGUAGE}}})});
    const payload=await result.json() as any;
    if (!result.ok) throw new Error(payload.error?.message??`Meta API HTTP ${result.status}`);
    db.prepare("UPDATE messages SET status='sent',provider_message_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?").run(payload.messages?.[0]?.id??null,id);
    return res.json({id,status:"sent"});
  } catch(error) {
    db.prepare("UPDATE messages SET status='failed',error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?").run(String(error),id);
    return res.status(502).json({id,status:"failed",error:String(error)});
  }
});
app.get("/webhooks/whatsapp", (req,res)=>{
  if(req.query["hub.mode"]==="subscribe"&&req.query["hub.verify_token"]===config.WEBHOOK_VERIFY_TOKEN) return res.status(200).send(req.query["hub.challenge"]);
  res.sendStatus(403);
});
app.post("/webhooks/whatsapp", (req,res)=>{
  if (!config.WHATSAPP_APP_SECRET) return res.status(503).json({error:"Webhook signature validation is not configured"});
  const signature=(req.header("x-hub-signature-256")??"").replace(/^sha256=/,""), raw=(req as Request & {rawBody?:Buffer}).rawBody;
  if (!raw || !/^[a-f0-9]{64}$/i.test(signature)) return res.sendStatus(401);
  const expected=createHmac("sha256",config.WHATSAPP_APP_SECRET).update(raw).digest();
  const received=Buffer.from(signature,"hex");
  if (received.length!==expected.length || !timingSafeEqual(received,expected)) return res.sendStatus(401);
  const statuses=req.body?.entry?.flatMap((e:any)=>e.changes??[]).flatMap((c:any)=>c.value?.statuses??[])??[];
  const update=db.prepare("UPDATE messages SET status=?,updated_at=CURRENT_TIMESTAMP WHERE provider_message_id=?");
  for(const s of statuses) if(["sent","delivered","read","failed"].includes(s.status)) update.run(s.status,s.id);
  res.sendStatus(200);
});
app.use((err:unknown,_req:Request,res:Response,_next:NextFunction)=>{ console.error(err); res.status(500).json({error:"internal server error"}); });
app.listen(config.PORT,config.HOST,()=>console.log(JSON.stringify({event:"server_started",host:config.HOST,port:config.PORT,database:config.DATABASE_PATH})));
