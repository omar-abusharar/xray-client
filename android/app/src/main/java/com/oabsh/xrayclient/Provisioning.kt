package com.oabsh.xrayclient

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Redeems an access code with the provisioning service and gets back a vless:// link.
 *
 * The response is a credential — it is the client's whole authentication — so this only
 * ever speaks HTTPS. Sending a code over plaintext would let anyone on the path collect
 * both the code and the profile it unlocks.
 */
object Provisioning {

    /** Change this if the service moves. Must stay https. */
    const val BASE_URL = "https://your-server.example:8443"

    class RedeemError(message: String) : Exception(message)

    /**
     * Blocking network call — never run this on the main thread.
     * Returns the parsed profile, or throws RedeemError with a message fit to show a user.
     */
    fun redeem(code: String): Profile {
        val cleaned = code.trim().uppercase()
        if (cleaned.isEmpty()) throw RedeemError("Enter a code")

        if (!BASE_URL.startsWith("https://")) {
            throw RedeemError("Refusing to send a code over an insecure connection")
        }

        val conn = (URL("$BASE_URL/redeem").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Content-Type", "application/json")
        }

        try {
            conn.outputStream.use {
                it.write(JSONObject().put("code", cleaned).toString().toByteArray())
            }

            val status = conn.responseCode
            val body = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (status !in 200..299) {
                val message = runCatching { JSONObject(body).optString("error") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: when (status) {
                        429 -> "Too many attempts. Wait a few minutes."
                        else -> "Server refused the code ($status)"
                    }
                throw RedeemError(message)
            }

            val link = runCatching { JSONObject(body).optString("link") }.getOrNull()
            if (link.isNullOrBlank()) throw RedeemError("Server sent an empty response")

            return VlessUri.parse(link)
        } catch (e: RedeemError) {
            throw e
        } catch (e: VlessUri.ParseError) {
            throw RedeemError("Server sent a profile this app can't use: ${e.message}")
        } catch (e: Exception) {
            throw RedeemError("Could not reach the server. Check your connection.")
        } finally {
            conn.disconnect()
        }
    }
}
