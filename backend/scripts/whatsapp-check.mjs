import "dotenv/config";

const version = process.env.WHATSAPP_API_VERSION || "v27.0";
const token = process.env.WHATSAPP_ACCESS_TOKEN || "";
const phoneNumberId = process.env.WHATSAPP_PHONE_NUMBER_ID || "";
const businessAccountId = process.env.WHATSAPP_BUSINESS_ACCOUNT_ID || "";

if (!token || !phoneNumberId || !businessAccountId) {
  console.error("Missing WhatsApp setup values. Fill WHATSAPP_ACCESS_TOKEN, WHATSAPP_PHONE_NUMBER_ID, and WHATSAPP_BUSINESS_ACCOUNT_ID in backend/.env.");
  process.exit(2);
}

async function get(path) {
  const response = await fetch(`https://graph.facebook.com/${version}/${path}`, {
    headers: { Authorization: `Bearer ${token}` },
    signal: AbortSignal.timeout(15000)
  });
  const payload = await response.json();
  if (!response.ok) {
    const message = payload?.error?.message || `Meta API returned HTTP ${response.status}`;
    throw new Error(message);
  }
  return payload;
}

try {
  const phone = await get(`${encodeURIComponent(phoneNumberId)}?fields=display_phone_number,verified_name,quality_rating,code_verification_status`);
  const query = new URLSearchParams({ fields: "name,status,language,category", limit: "100" });
  const templates = await get(`${encodeURIComponent(businessAccountId)}/message_templates?${query}`);
  console.log(JSON.stringify({
    ok: true,
    graphApiVersion: version,
    sender: {
      displayPhoneNumber: phone.display_phone_number ?? null,
      verifiedName: phone.verified_name ?? null,
      qualityRating: phone.quality_rating ?? null,
      verificationStatus: phone.code_verification_status ?? null
    },
    templates: (templates.data ?? []).map(({ name, status, language, category }) => ({ name, status, language, category }))
  }, null, 2));
} catch (error) {
  console.error(`WhatsApp setup check failed: ${error instanceof Error ? error.message : "Unknown error"}`);
  process.exit(1);
}
