package com.mendelev.mpos.domain.backup

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

class ProtectedNativeBackupTest {
    private fun directory()=Files.createTempDirectory("protected-backup").toFile()
    private fun reject(target: File,action: ()->Unit) {
        try {action();fail("Untrusted backup accepted")} catch(_:BackupFailure) {}
        assertFalse(target.exists())
    }
    @Test fun portableRoundtripIsRandomizedAndDoesNotContainCredentials() {
        val root=directory()
        try {
            val bytes=("fixture-api-secret "+"🙂".repeat(20000)).toByteArray()
            val input=File(root,"input").apply {writeBytes(bytes)};val a=File(root,"a");val b=File(root,"b");val out=File(root,"output")
            val pass="fixture-backup-password".toCharArray()
            ProtectedNativeBackup.seal(input,a,pass);ProtectedNativeBackup.seal(input,b,pass)
            assertFalse(a.readBytes().contentEquals(b.readBytes()));assertFalse(a.readText().contains("fixture-api-secret"))
            ProtectedNativeBackup.open(a,out,pass);assertArrayEquals(bytes,out.readBytes())
            assertEquals("fixture-backup-password",pass.concatToString())
        } finally {root.deleteRecursively()}
    }
    @Test fun wrongPasswordTamperingReorderingTruncationAndAppendedDataAreRejected() {
        val root=directory()
        try {
            val input=File(root,"input").apply {writeBytes(ByteArray(140000) {(it%251).toByte()})};val encrypted=File(root,"encrypted")
            ProtectedNativeBackup.seal(input,encrypted,"fixture".toCharArray());val target=File(root,"output")
            reject(target) {ProtectedNativeBackup.open(encrypted,target,"wrong".toCharArray())}
            val original=encrypted.readBytes()
            val variations=listOf(
                original.copyOf().apply {this[12]=(this[12].toInt() xor 1).toByte()},
                original.copyOf().apply {this[100]=(this[100].toInt() xor 1).toByte()},
                original.copyOf(original.size-20),original.copyOf(original.size-1),original+byteArrayOf(0),
                original.copyOf().apply {val start=36;val frame=4+65536+16;val first=copyOfRange(start,start+frame);copyOfRange(start+frame,start+2*frame).copyInto(this,start);first.copyInto(this,start+frame)}
            )
            for((i,bytes) in variations.withIndex()) {
                val changed=File(root,"changed-$i").apply {writeBytes(bytes)}
                reject(target) {ProtectedNativeBackup.open(changed,target,"fixture".toCharArray())}
            }
        } finally {root.deleteRecursively()}
    }
    @Test fun legacyZipRemainsReadableAndCancellationLeavesNoOutput() {
        val root=directory()
        try {
            val input=File(root,"legacy.zip").apply {writeBytes(byteArrayOf(80,75,3,4,5))};val target=File(root,"out")
            ProtectedNativeBackup.open(input,target,charArrayOf());assertArrayEquals(input.readBytes(),target.readBytes());target.delete()
            try {ProtectedNativeBackup.seal(input,target,"fixture".toCharArray()) {throw CancellationException()};fail()} catch(_:CancellationException) {}
            assertFalse(target.exists())
            val encrypted=File(root,"encrypted");ProtectedNativeBackup.seal(input,encrypted,"fixture".toCharArray())
            try {ProtectedNativeBackup.open(encrypted,target,"fixture".toCharArray()) {throw CancellationException()};fail()} catch(_:CancellationException) {}
            assertFalse(target.exists())
        } finally {root.deleteRecursively()}
    }
}
