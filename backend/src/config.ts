import "dotenv/config";
import { z } from "zod";

const schema = z.object({
  NODE_ENV: z.enum(["development", "test", "production"]).default("development"),
  HOST: z.string().default("127.0.0.1"),
  PORT: z.coerce.number().int().min(1).max(65535).default(8787),
  DATABASE_PATH: z.string().default("./data/callconnect.sqlite"),
  DEVICE_API_TOKEN: z.string().min(16).default("local-development-device-token-change-this"),
  ADMIN_API_TOKEN: z.string().min(24).optional().default(""),
  ADMIN_USERNAME: z.string().trim().min(1).max(64).default("admin"),
  ADMIN_PASSWORD: z.string().max(256).optional().default(""),
  RESEND_API_KEY: z.string().optional().default(""),
  EMAIL_FROM: z.string().optional().default(""),
  PLAY_PACKAGE_NAME: z.string().default("com.callconnectai.app"),
  PLAY_SUBSCRIPTION_PRODUCT_ID: z.string().default("callconnectai_premium_monthly"),
  PLAY_SERVICE_ACCOUNT_JSON: z.string().optional().default(""),
  PUBSUB_OIDC_AUDIENCE: z.string().url().optional().default(""),
  PUBSUB_OIDC_EMAIL: z.string().email().optional().default(""),
  WHATSAPP_ACCESS_TOKEN: z.string().optional().default(""),
  WHATSAPP_PHONE_NUMBER_ID: z.string().optional().default(""),
  WHATSAPP_BUSINESS_ACCOUNT_ID: z.string().optional().default(""),
  WHATSAPP_API_VERSION: z.string().optional().default("v27.0"),
  WHATSAPP_TEMPLATE_LANGUAGE: z.string().optional().default("en_US"),
  WHATSAPP_APP_SECRET: z.string().optional().default(""),
  WEBHOOK_VERIFY_TOKEN: z.string().optional().default("")
});
export const config = schema.parse(process.env);
if (config.NODE_ENV === "production" && (config.DEVICE_API_TOKEN === "local-development-device-token-change-this" || !config.ADMIN_API_TOKEN)) {
  throw new Error("Production requires explicit DEVICE_API_TOKEN and ADMIN_API_TOKEN secrets.");
}
