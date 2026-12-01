package com.limelight.nvstream.http

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONException
import org.json.JSONObject

private const val MAX_REQUEST_BYTES = 1024 * 1024
private const val MAX_RESPONSE_BYTES = 256 * 1024L

internal suspend fun postCrownAiCompletion(client: OkHttpClient, url: HttpUrl, request: JSONObject): String =
    withContext(Dispatchers.Default) {
        if (request.optBoolean("stream") || (request.optJSONArray("messages")?.length() ?: 0) == 0) {
            throw IOException("Expected a non-streaming chat request")
        }
        val bytes = request.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_REQUEST_BYTES) throw IOException("AI request exceeds the size limit")
        // Also suppress HTTP follow-ups that would replay the model request (e.g. 503 Retry-After: 0).
        val body = object : RequestBody() {
            override fun contentType() = "application/json; charset=utf-8".toMediaType()
            override fun contentLength() = bytes.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
        }
        val call = client.newCall(Request.Builder().url(url).post(body).build())
        suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val content = response.use {
                            if (!it.isSuccessful) throw HostHttpResponseException(it.code, "AI request failed")
                            val limited = it.peekBody(MAX_RESPONSE_BYTES + 1)
                            if (limited.contentLength() > MAX_RESPONSE_BYTES) throw IOException("AI response exceeds the size limit")
                            val message = JSONObject(limited.string()).optJSONArray("choices")
                                ?.optJSONObject(0)?.optJSONObject("message")
                            (message?.opt("content") as? String)?.takeIf { value -> value.isNotBlank() }
                                ?: throw IOException("AI response has no message content")
                        }
                        result.resume(content)
                    } catch (e: IOException) {
                        result.resumeWithException(e)
                    } catch (_: JSONException) {
                        // Parser messages can include private prompt text echoed by the provider.
                        result.resumeWithException(IOException("Malformed AI response"))
                    }
                }
            })
        }
    }
