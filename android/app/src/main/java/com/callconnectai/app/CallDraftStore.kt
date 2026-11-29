package com.callconnectai.app

import android.content.Context
import android.net.Uri

/** Stores a user's individual draft and optional image for each local call record. */
object CallDraftStore {
    private fun prefs(context: Context) = context.getSharedPreferences("call_drafts", Context.MODE_PRIVATE)
    private fun messageKey(callId: String) = "message:$callId"
    private fun templateKey(callId: String) = "template:$callId"
    private fun imageKey(callId: String) = "image:$callId"

    fun message(context: Context, callId: String): String? = prefs(context).getString(messageKey(callId), null)
    fun template(context: Context, callId: String): String? = prefs(context).getString(templateKey(callId), null)
    fun image(context: Context, callId: String): Uri? = prefs(context).getString(imageKey(callId), null)?.let(Uri::parse)

    fun save(context: Context, callId: String, template: String, message: String) {
        prefs(context).edit()
            .putString(templateKey(callId), template)
            .putString(messageKey(callId), message)
            .apply()
    }

    fun saveImage(context: Context, callId: String, image: Uri?) {
        prefs(context).edit().apply {
            if (image == null) remove(imageKey(callId)) else putString(imageKey(callId), image.toString())
        }.apply()
    }
}
