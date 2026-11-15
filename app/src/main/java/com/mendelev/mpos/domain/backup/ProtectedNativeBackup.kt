package com.mendelev.mpos.domain.backup

import java.io.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable authenticated envelope; bounded AEAD frames avoid buffering a complete backup in RAM. */
object ProtectedNativeBackup {
    private val magic="MPOSENC1".toByteArray(Charsets.US_ASCII)
    private const val SALT=16
    private const val NONCE=12
    private const val CHUNK=64*1024
    private const val ROUNDS=600_000
    private const val MAX=NativeBackupArchive.MAX_TOTAL+16*1024*1024
    private fun key(password: CharArray,salt: ByteArray): ByteArray {
        require(password.size in 1..128) {"Введите пароль резервной копии"}
        val spec=PBEKeySpec(password,salt,ROUNDS,256)
        return try {SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded} finally {spec.clearPassword()}
    }
    private fun frame(mode: Int,key: ByteArray,header: ByteArray,index: Int,length: Int): Cipher {
        val nonce=header.copyOfRange(magic.size+SALT,header.size)
        ByteBuffer.wrap(nonce,8,4).putInt(index)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce))
            updateAAD(header);updateAAD(ByteBuffer.allocate(8).putInt(index).putInt(length).array())
        }
    }
    fun seal(source: File,target: File,password: CharArray,check: ()->Unit={}) {
        require(source.canonicalPath!=target.canonicalPath)
        if(source.length() !in 1..MAX) throw BackupFailure("size","Файл превышает ограничения")
        val random=SecureRandom();val salt=ByteArray(SALT).also(random::nextBytes);val nonce=ByteArray(NONCE).also(random::nextBytes)
        val header=magic+salt+nonce;val key=key(password,salt)
        try {source.inputStream().buffered().use {input->FileOutputStream(target).use {raw->
            val out=DataOutputStream(BufferedOutputStream(raw));out.write(header);var index=0;var total=0L
            while(true) {
                check();val bytes=input.readNBytes(CHUNK);total+=bytes.size;if(total>MAX) throw BackupFailure("size","Файл превышает ограничения")
                out.writeInt(bytes.size);out.write(frame(Cipher.ENCRYPT_MODE,key,header,index++,bytes.size).doFinal(bytes))
                if(bytes.isEmpty()) break // authenticated EOF: truncation cannot look successful
            }
            out.flush();raw.fd.sync()
        }}} catch(e:Exception) {target.delete();throw e} finally {key.fill(0)}
    }
    /** Legacy ZIP remains readable. Encrypted authentication failure never falls back to ZIP. */
    fun open(source: File,target: File,password: CharArray,check: ()->Unit={}) {
        require(source.canonicalPath!=target.canonicalPath)
        if(source.length() !in 1..MAX+1024*1024) throw BackupFailure("size","Файл превышает ограничения")
        val header=source.inputStream().use {it.readNBytes(magic.size+SALT+NONCE)}
        if(header.size>=2 && header[0]==80.toByte() && header[1]==75.toByte()) {
            try {source.inputStream().use {input->FileOutputStream(target).use {out->val buffer=ByteArray(CHUNK)
                while(true) {check();val n=input.read(buffer);if(n<0) break;out.write(buffer,0,n)};out.fd.sync()}}} catch(e:Exception) {target.delete();throw e}
            return
        }
        if(header.size!=magic.size+SALT+NONCE || !header.copyOfRange(0,magic.size).contentEquals(magic)) throw BackupFailure("version","Формат резервной копии не поддерживается")
        val key=key(password,header.copyOfRange(magic.size,magic.size+SALT))
        try {source.inputStream().buffered().use {raw->
            val input=DataInputStream(raw);input.readFully(ByteArray(header.size))
            FileOutputStream(target).use {out->var index=0;var total=0L
                while(true) {
                    check();val size=input.readInt();if(size !in 0..CHUNK) throw BackupFailure("password","Резервная копия повреждена")
                    total+=size;if(total>MAX) throw BackupFailure("size","Файл превышает ограничения")
                    val encrypted=ByteArray(size+16);input.readFully(encrypted)
                    out.write(frame(Cipher.DECRYPT_MODE,key,header,index++,size).doFinal(encrypted))
                    if(size==0) {if(input.read()!=-1) throw BackupFailure("password","Резервная копия повреждена");break}
                }
                out.fd.sync()
            }
        }} catch(e:Exception) {
            target.delete()
            if(e is javax.crypto.AEADBadTagException || e is EOFException) throw BackupFailure("password","Неверный пароль или резервная копия повреждена")
            throw e
        } finally {key.fill(0)}
    }
}
