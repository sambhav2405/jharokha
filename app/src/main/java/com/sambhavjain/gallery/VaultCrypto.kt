package com.sambhavjain.gallery

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Key hierarchy of the private folder
 *
 *   PIN --Argon2id(64 MiB, t=3)--> KEK_pin
 *   MK (random 256 bit master key)  is stored three ways:
 *      wrapPin = KeystoreKey_wrap( AES-GCM_KEKpin(MK) )   <- the PIN-derived layer is inside a hardware-bound layer, so a
 *                                                           stolen copy of the file cannot even be brute-forced off the phone
 *      wrapBio = KeystoreKey_bio ( MK )                    <- optional, key needs fingerprint/face for every use
 *      wrapRec = AES-GCM_HMAC(recoveryKey)(MK)             <- optional 160-bit recovery key shown once
 *   Files: Tink AES-256-GCM-HKDF streaming (1 MiB segments) keyed from HMAC(MK,"file"), random salt per file, file id as AAD.
 *   Index + thumbnails: AES-256-GCM with keys from HMAC(MK,"index") / HMAC(MK,"thumb").
 */
object VaultCrypto {
    private const val AKS = "AndroidKeyStore"
    const val KEY_WRAP = "sg_wrap_v1"
    const val KEY_BIO = "sg_bio_v1"
    private val rnd = SecureRandom()

    // Argon2id cost. Stored in the header, so it can be raised later without breaking old vaults.
    const val ARGON_MEM_KB = 128 * 1024
    const val ARGON_T = 4
    const val ARGON_P = 1

    fun random(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
    private fun ks() = KeyStore.getInstance(AKS).apply { load(null) }

    // ------------------------------------------------------------------ hardware keys
    private fun generate(alias: String, bio: Boolean): SecretKey {
        fun spec(strongBox: Boolean): KeyGenParameterSpec {
            val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
            if (bio) {
                b.setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
                if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            }
            if (strongBox && Build.VERSION.SDK_INT >= 28) b.setIsStrongBoxBacked(true)
            return b.build()
        }
        fun make(sb: Boolean) = javax.crypto.KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, AKS).apply { init(spec(sb)) }.generateKey()
        return try { make(true) } catch (e: Exception) {
            if (e is IllegalStateException) throw e         // e.g. no biometric enrolled
            make(false)                                       // no StrongBox on this phone: normal secure hardware (TEE)
        }
    }
    fun wrapKey(): SecretKey = (ks().getKey(KEY_WRAP, null) as? SecretKey) ?: generate(KEY_WRAP, false)
    fun bioKey(create: Boolean): SecretKey? = (ks().getKey(KEY_BIO, null) as? SecretKey) ?: if (create) generate(KEY_BIO, true) else null
    fun deleteBioKey() { try { ks().deleteEntry(KEY_BIO) } catch (_: Throwable) {} }
    fun deleteAllKeys() { try { ks().deleteEntry(KEY_BIO); ks().deleteEntry(KEY_WRAP) } catch (_: Throwable) {} }

    fun hardwareLevel(): String = try {
        val k = wrapKey()
        val info = SecretKeyFactory.getInstance(k.algorithm, AKS).getKeySpec(k, KeyInfo::class.java) as KeyInfo
        if (Build.VERSION.SDK_INT >= 31) when (info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox (dedicated security chip)"
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE (hardware-backed)"
            else -> "Software only (weak)"
        } else if (info.isInsideSecureHardware) "Hardware-backed" else "Software only (weak)"
    } catch (_: Throwable) { "Unknown" }

    // ------------------------------------------------------------------ AES-GCM helpers (blob = ivLen | iv | ciphertext+tag)
    fun seal(key: SecretKey, plain: ByteArray, aad: ByteArray, soft: Boolean = false): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        if (soft) { val iv = random(12); c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) } else c.init(Cipher.ENCRYPT_MODE, key)
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return byteArrayOf(c.iv.size.toByte()) + c.iv + ct
    }
    fun open(key: SecretKey, blob: ByteArray, aad: ByteArray): ByteArray {
        val n = blob[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 1, n))
        c.updateAAD(aad)
        return c.doFinal(blob, 1 + n, blob.size - 1 - n)
    }
    fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    fun sub(mk: ByteArray, label: String) = hmac(mk, label.toByteArray())
    fun softKey(b: ByteArray) = SecretKeySpec(b, "AES")

    fun argon2(pin: CharArray, salt: ByteArray, m: Int, t: Int, p: Int): ByteArray {
        val bytes = String(pin).toByteArray(Charsets.UTF_8)
        val out = ByteArray(32)
        try {
            val g = Argon2BytesGenerator()
            g.init(Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withIterations(t).withMemoryAsKB(m).withParallelism(p).withSalt(salt).build())
            g.generateBytes(bytes, out)
        } finally { bytes.fill(0) }
        return out
    }

    // ------------------------------------------------------------------ header (nothing in it is usable without the PIN/hardware)
    class Header(val salt: ByteArray, val m: Int, val t: Int, val p: Int, val wrapPin: ByteArray, val wrapBio: ByteArray?, val wrapRec: ByteArray?, val recSalt: ByteArray?, val strict: Boolean = false)

    // Several private folders can exist side by side. Nothing in the app lists them: the PIN you type decides which one opens.
    @Volatile var slot = "v1"
    private fun dirOf(ctx: Context, s: String) = if (s == "v1") File(ctx.filesDir, "v1") else File(ctx.filesDir, "vx/$s")
    fun root(ctx: Context) = dirOf(ctx, slot)
    fun slots(ctx: Context): List<String> = (listOf("v1") + (File(ctx.filesDir, "vx").list()?.sorted() ?: emptyList())).filter { File(dirOf(ctx, it), "vault.hdr").exists() }
    private fun hdrFile(ctx: Context) = File(root(ctx), "vault.hdr")
    fun exists(ctx: Context) = slots(ctx).isNotEmpty()
    private fun <T> inSlot(s: String, block: () -> T): T { val old = slot; slot = s; try { return block() } finally { slot = old } }
    fun isMain() = slot == "v1"
    fun mainHasBio(ctx: Context) = inSlot("v1") { readHeader(ctx)?.wrapBio != null }
    fun anyRecovery(ctx: Context) = slots(ctx).any { s -> inSlot(s) { hasRecovery(ctx) } }

    /** Tries the PIN on every folder. On success [slot] points at the folder that opened. */
    fun unlockAny(ctx: Context, pin: CharArray): ByteArray? {
        val keks = HashMap<String, ByteArray>()
        try {
            for (s in slots(ctx)) {
                val h = inSlot(s) { readHeader(ctx) } ?: continue
                if (h.strict) continue
                val kek = keks.getOrPut(b64(h.salt) + ":" + h.m + ":" + h.t) { argon2(pin, h.salt, h.m, h.t, h.p) }
                val mk = try { open(softKey(kek), open(wrapKey(), h.wrapPin, "sg-ks".toByteArray()), "sg-pin".toByteArray()) } catch (_: Throwable) { null }
                if (mk != null) { slot = s; return mk }
            }
            return null
        } finally { keks.values.forEach { it.fill(0) } }
    }
    /** The folder that needs fingerprint + PIN, if any. */
    fun strictSlot(ctx: Context) = slots(ctx).firstOrNull { s -> inSlot(s) { isStrict(ctx) } }
    fun pinInUse(ctx: Context, pin: CharArray): Boolean { val old = slot; val mk = unlockAny(ctx, pin); slot = old; mk?.fill(0); return mk != null }
    fun readHeader(ctx: Context): Header? = try {
        val o = JSONObject(hdrFile(ctx).readText())
        Header(unb64(o.getString("salt")), o.getInt("m"), o.getInt("t"), o.getInt("p"), unb64(o.getString("wp")),
            o.optString("wb").takeIf { it.isNotEmpty() }?.let { unb64(it) }, o.optString("wr").takeIf { it.isNotEmpty() }?.let { unb64(it) },
            o.optString("rs").takeIf { it.isNotEmpty() }?.let { unb64(it) }, o.optBoolean("st", false))
    } catch (_: Throwable) { null }
    private fun writeHeader(ctx: Context, h: Header) {
        val o = JSONObject().put("v", 1).put("salt", b64(h.salt)).put("m", h.m).put("t", h.t).put("p", h.p).put("wp", b64(h.wrapPin))
        h.wrapBio?.let { o.put("wb", b64(it)) }; h.wrapRec?.let { o.put("wr", b64(it)) }; h.recSalt?.let { o.put("rs", b64(it)) }; o.put("st", h.strict)
        atomicWrite(hdrFile(ctx), o.toString().toByteArray())
    }
    fun atomicWrite(f: File, data: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        java.io.FileOutputStream(tmp).use { it.write(data); it.fd.sync() }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun wrapWithPin(pin: CharArray, mk: ByteArray, salt: ByteArray, m: Int = ARGON_MEM_KB, t: Int = ARGON_T, p: Int = ARGON_P): ByteArray {
        val kek = argon2(pin, salt, m, t, p)
        try {
            val inner = seal(softKey(kek), mk, "sg-pin".toByteArray(), soft = true)
            return seal(wrapKey(), inner, "sg-ks".toByteArray())
        } finally { kek.fill(0) }
    }

    /** Creates a brand new vault. Returns the master key (kept in memory by the session). */
    fun create(ctx: Context, pin: CharArray): ByteArray {
        val mk = random(32)
        // extra folders reuse the first folder's salt and cost, so one PIN stretch can be tried against all of them
        val first = slots(ctx).firstOrNull()?.let { s -> inSlot(s) { readHeader(ctx) } }
        slot = if (first == null) "v1" else random(8).joinToString("") { "%02x".format(it) }
        val salt = first?.salt ?: random(16)
        val m = first?.m ?: ARGON_MEM_KB; val t = first?.t ?: ARGON_T; val p = first?.p ?: ARGON_P
        writeHeader(ctx, Header(salt, m, t, p, wrapWithPin(pin, mk, salt, m, t, p), null, null, null))
        return mk
    }

    /** null = wrong PIN. */
    fun unlockWithPin(ctx: Context, pin: CharArray): ByteArray? {
        val h = readHeader(ctx) ?: return null
        val kek = argon2(pin, h.salt, h.m, h.t, h.p)
        return try {
            val inner = open(wrapKey(), h.wrapPin, "sg-ks".toByteArray())
            open(softKey(kek), inner, "sg-pin".toByteArray())
        } catch (_: Throwable) { null } finally { kek.fill(0) }
    }

    fun changePin(ctx: Context, mk: ByteArray, newPin: CharArray) {
        val h = readHeader(ctx)!!
        writeHeader(ctx, Header(h.salt, h.m, h.t, h.p, wrapWithPin(newPin, mk, h.salt, h.m, h.t, h.p), h.wrapBio, h.wrapRec, h.recSalt, false))
    }

    // ------------------------------------------------------------------ strict mode: fingerprint AND PIN
    // The PIN layer is sealed by a key that only works right after a live fingerprint/face check, so even someone who
    // controls the phone's software cannot test PIN guesses offline: every single guess would need the real finger.
    fun isStrict(ctx: Context) = readHeader(ctx)?.strict == true

    /** cipher: ENCRYPT cipher of the bio key, already authenticated. PIN must be right (checked by caller). */
    fun enableStrict(ctx: Context, mk: ByteArray, pin: CharArray, cipher: Cipher) {
        val h = readHeader(ctx)!!
        val kek = argon2(pin, h.salt, h.m, h.t, h.p)
        try {
            val inner = seal(softKey(kek), mk, "sg-pin".toByteArray(), soft = true)
            val ct = cipher.doFinal(inner)
            writeHeader(ctx, Header(h.salt, h.m, h.t, h.p, byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + ct, null, h.wrapRec, h.recSalt, true))
        } finally { kek.fill(0) }
    }
    fun strictDecryptCipher(ctx: Context): Cipher? {
        val h = readHeader(ctx) ?: return null
        val key = bioKey(false) ?: return null
        val n = h.wrapPin[0].toInt()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, h.wrapPin, 1, n)) }
    }
    fun unlockStrict(ctx: Context, pin: CharArray, authed: Cipher): ByteArray? {
        val h = readHeader(ctx) ?: return null
        val kek = argon2(pin, h.salt, h.m, h.t, h.p)
        return try {
            val n = h.wrapPin[0].toInt()
            val inner = authed.doFinal(h.wrapPin, 1 + n, h.wrapPin.size - 1 - n)
            open(softKey(kek), inner, "sg-pin".toByteArray())
        } catch (_: Throwable) { null } finally { kek.fill(0) }
    }
    fun disableStrict(ctx: Context, mk: ByteArray, pin: CharArray) {
        val h = readHeader(ctx)!!
        writeHeader(ctx, Header(h.salt, h.m, h.t, h.p, wrapWithPin(pin, mk, h.salt, h.m, h.t, h.p), null, h.wrapRec, h.recSalt, false))
    }

    // recovery key: 160 random bits shown once as 8 groups of 4 base32 characters
    private const val B32 = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    fun newRecovery(ctx: Context, mk: ByteArray): String {
        val raw = random(20)
        val salt = random(16)
        val h = readHeader(ctx)!!
        writeHeader(ctx, Header(h.salt, h.m, h.t, h.p, h.wrapPin, h.wrapBio, seal(softKey(hmac(salt, raw)), mk, "sg-rec".toByteArray(), soft = true), salt, h.strict))
        val sb = StringBuilder(); var bits = 0; var acc = 0
        for (b in raw) { acc = (acc shl 8) or (b.toInt() and 0xFF); bits += 8; while (bits >= 5) { sb.append(B32[(acc shr (bits - 5)) and 31]); bits -= 5 } }
        raw.fill(0)
        return sb.toString().chunked(4).joinToString("-")
    }
    fun unlockWithRecovery(ctx: Context, text: String): ByteArray? {
        for (s in slots(ctx)) { val mk = inSlot(s) { recoverHere(ctx, text) }; if (mk != null) { slot = s; return mk } }
        return null
    }
    private fun recoverHere(ctx: Context, text: String): ByteArray? {
        val h = readHeader(ctx) ?: return null
        val wr = h.wrapRec ?: return null; val rs = h.recSalt ?: return null
        val s = text.uppercase().filter { it in B32 }
        if (s.length != 32) return null
        val raw = ByteArray(20); var bits = 0; var acc = 0; var o = 0
        for (ch in s) { acc = (acc shl 5) or B32.indexOf(ch); bits += 5; if (bits >= 8) { raw[o++] = (acc shr (bits - 8)).toByte(); bits -= 8 } }
        return try { open(softKey(hmac(rs, raw)), wr, "sg-rec".toByteArray()) } catch (_: Throwable) { null } finally { raw.fill(0) }
    }
    fun hasRecovery(ctx: Context) = readHeader(ctx)?.wrapRec != null
    fun hasBio(ctx: Context) = readHeader(ctx)?.wrapBio != null

    fun setBioWrap(ctx: Context, blob: ByteArray?) {
        val h = readHeader(ctx) ?: return
        writeHeader(ctx, Header(h.salt, h.m, h.t, h.p, h.wrapPin, blob, h.wrapRec, h.recSalt, h.strict))
        if (blob == null) deleteBioKey()
    }

    // ------------------------------------------------------------------ brute-force protection (state sealed with the hardware key)
    class Lock(val fails: Int, val until: Long, val lastSeen: Long)
    private fun lockFile(ctx: Context) = File(ctx.filesDir, "vault_state.bin")
    fun readLock(ctx: Context): Lock = try {
        val o = JSONObject(String(open(wrapKey(), lockFile(ctx).readBytes(), "sg-state".toByteArray())))
        Lock(o.getInt("f"), o.getLong("u"), o.getLong("s"))
    } catch (_: Throwable) { Lock(0, 0, 0) }
    fun writeLock(ctx: Context, l: Lock) {
        try { atomicWrite(lockFile(ctx), seal(wrapKey(), JSONObject().put("f", l.fails).put("u", l.until).put("s", l.lastSeen).toString().toByteArray(), "sg-state".toByteArray())) } catch (_: Throwable) {}
    }
    /** Seconds of waiting after the n-th wrong PIN in a row. First 4 tries are free. */
    fun delayFor(fails: Int): Long = when {
        fails < 5 -> 0; fails == 5 -> 30; fails == 6 -> 60; fails == 7 -> 300; fails == 8 -> 900; fails == 9 -> 3600; else -> 6 * 3600
    } * 1000L
    /** Remaining wait in ms (clock rolled back does not help: we use the latest time ever seen). */
    fun waitLeft(ctx: Context): Long {
        val l = readLock(ctx); val now = maxOf(System.currentTimeMillis(), l.lastSeen)
        return (l.until - now).coerceAtLeast(0)
    }
    fun registerFail(ctx: Context): Int {
        val l = readLock(ctx); val now = maxOf(System.currentTimeMillis(), l.lastSeen)
        val f = l.fails + 1
        writeLock(ctx, Lock(f, now + delayFor(f), now)); return f
    }
    fun registerOk(ctx: Context) = writeLock(ctx, Lock(0, 0, System.currentTimeMillis()))
    fun failCount(ctx: Context) = readLock(ctx).fails

    // ------------------------------------------------------------------ environment warning (a hint, never a promise)
    fun environmentWarnings(ctx: Context): List<String> {
        val w = ArrayList<String>()
        val rootFiles = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/data/local/bin/su", "/data/local/xbin/su", "/system/app/Superuser.apk", "/data/adb/magisk")
        if (rootFiles.any { File(it).exists() }) w += "This phone looks rooted. On a rooted phone another app can read the unlocked vault from memory."
        if (Build.TAGS?.contains("test-keys") == true) w += "This phone runs a test/custom build of Android."
        if (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 || android.os.Debug.isDebuggerConnected()) w += "A debugger is attached or this app is debuggable."
        return w
    }
}
