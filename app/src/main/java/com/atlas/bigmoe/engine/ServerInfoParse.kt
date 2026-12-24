package com.atlas.bigmoe.engine

import org.json.JSONObject

/**
 * What `GET /api/info` and every `state` event say about the loaded model, for the composer's
 * attachments. Pure, so it is tested on the JVM (Server.kt itself touches Android's keystore).
 */
object ServerInfoParse {
    /** `model.vision`: the loaded model reads images, it was loaded with its projector file (docs/server-api.md, "Images"). */
    fun vision(info: JSONObject): Boolean = info.optJSONObject("model")?.optBoolean("vision", false) ?: false

    /** `model.n_ctx`: the loaded model's context in tokens, 0 when the server does not say. */
    fun nCtx(info: JSONObject): Int = info.optJSONObject("model")?.optInt("n_ctx", 0) ?: 0
}
