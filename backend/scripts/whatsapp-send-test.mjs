import "dotenv/config";
import readline from "node:readline/promises";
import { stdin as input, stdout as output } from "node:process";

const version = process.env.WHATSAPP_API_VERSION || "v27.0";
const token = process.env.WHATSAPP_ACCESS_TOKEN || "";
const phoneNumberId = process.env.WHATSAPP_PHONE_NUMBER_ID || "";

if (!token || !phoneNumberId) {
  console.error("Missing WHATSAPP_ACCESS_TOKEN or WHATSAPP_PHONE_NUMBER_ID in backend/.env.");
  process.exit(2);
}

const rl = readline.createInterface({ input, output });
try {
  const recipient = (await rl.question("Recipient WhatsApp number (international format, verified in Meta test recipients): ")).trim();
  if (!/^\+[1-9]\d{7,14}$/.test(recipient)) throw new Error("Enter an international number such as +14155552671.");
  const confirmation = (await rl.question(`Send one English hello_world test message to ${recipient}? Type SEND to continue: `)).trim();
  if (confirmation !== "SEND") {
    console.log("No message sent.");
    process.exitCode = 0;
  } else {
    const response = await fetch(`https://graph.facebook.com/${version}/${encodeURIComponent(phoneNumberId)}/messages`, {
      method: "POST",
      headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        messaging_product: "whatsapp",
        to: recipient,
        type: "template",
        template: { name: "hello_world", language: { code: "en_US" } }
      }),
      signal: AbortSignal.timeout(20000)
    });
    const payload = await response.json();
    if (!response.ok) throw new Error(payload?.error?.message || `Meta API returned HTTP ${response.status}`);
    console.log(JSON.stringify({ ok: true, messageId: payload.messages?.[0]?.id ?? null, recipient }, null, 2));
  }
} catch (error) {
  console.error(`WhatsApp test send failed: ${error instanceof Error ? error.message : "Unknown error"}`);
  process.exitCode = 1;
} finally {
  rl.close();
}
