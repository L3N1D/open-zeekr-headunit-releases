package com.lenid.zoh.modules

import android.content.Context
import android.util.Base64
import com.lenid.zoh.R
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import javax.net.ssl.HttpsURLConnection

/** Source for signed profile and code catalogs and their hash-pinned packages. */
internal object ModuleUpdateSource {
    private const val BASE = "https://raw.githubusercontent.com/L3N1D/open-zeekr-headunit-releases/main/"

    fun download(path: String): ByteArray {
        val connection = URL(BASE + path).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 6000
            connection.readTimeout = 8000
            connection.instanceFollowRedirects = false
            check(connection.responseCode == 200)
            return connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 65536)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    fun publicKey(context: Context): ByteArray =
        context.resources.openRawResource(R.raw.module_update_key).use { it.readBytes() }

    fun verifiedCatalog(key: ByteArray, envelope: JSONObject): JSONObject {
        val payload = Base64.decode(envelope.getString("payload"), Base64.DEFAULT)
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
        verifier.update(payload)
        require(verifier.verify(Base64.decode(envelope.getString("signature"), Base64.DEFAULT)))
        return JSONObject(String(payload, Charsets.UTF_8))
    }

    fun verifyPackage(entry: JSONObject, bytes: ByteArray) {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(digest == entry.getString("sha256"))
    }
}
