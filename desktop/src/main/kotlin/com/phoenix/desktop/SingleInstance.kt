package com.phoenix.desktop

import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

/** Итог попытки передать команду работающему экземпляру. */
sealed class SendResult {
    /** Замок свободен: работающего экземпляра нет. */
    object NotRunning : SendResult()
    /** Экземпляр ответил (`ok`, `busy`, …). */
    data class Answered(val reply: String) : SendResult()
    /** Замок занят, но сокет не ответил за отведённое время. */
    object NoAnswer : SendResult()
}

/**
 * Один экземпляр окна. Замок — `FileChannel.tryLock()` на файле в [dir]: ОС снимает его при любой смерти процесса, включая `kill -9`.
 * Канал к работающему экземпляру — unix-сокет `phoenix.sock` в той же папке с правами 0600; команды — по строке: `show`, `quit`, `collect`.
 * Ограничение ОС: путь к сокету не длиннее ~107 байт; если папка данных лежит глубже, сокет не создаётся ([ipcError]), замок при этом работает.
 */
class SingleInstance private constructor(
    private val sockFile: File,
    private val channel: FileChannel,
    private val lock: FileLock,
    private val server: ServerSocketChannel?,
    val ipcError: String?,
) {
    @Volatile private var closed = false
    private var worker: Thread? = null

    private fun startServing(handler: (IpcCommand) -> String) {
        val s = server ?: return
        val t = Thread {
            while (!closed) {
                val c = try { s.accept() } catch (_: Exception) { break }
                try {
                    val line = readLine(c, 2_000)
                    val cmd = IpcCommand.parse(line)
                    val reply = if (cmd == null) "unknown" else try { handler(cmd) } catch (e: Throwable) { "error" }
                    c.write(ByteBuffer.wrap((reply + "\n").toByteArray()))
                } catch (_: Exception) {
                } finally {
                    try { c.close() } catch (_: Exception) { }
                }
            }
        }
        t.isDaemon = true
        t.name = "phoenix-ipc"
        t.start()
        worker = t
    }

    /** Освобождает замок и удаляет сокет. Можно вызывать несколько раз. */
    @Synchronized
    fun release() {
        if (closed) return
        closed = true
        try { server?.close() } catch (_: Exception) { }
        try { sockFile.delete() } catch (_: Exception) { }
        try { lock.release() } catch (_: Exception) { }
        try { channel.close() } catch (_: Exception) { }
    }

    companion object {
        fun lockFile(dir: File) = File(dir, "phoenix.lock")
        fun sockFile(dir: File) = File(dir, "phoenix.sock")

        /** Читает одну строку (до перевода строки) не дольше [timeoutMs]; пусто — null. */
        private fun readLine(c: SocketChannel, timeoutMs: Long): String? {
            c.configureBlocking(false)
            val buf = ByteBuffer.allocate(128)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val n = c.read(buf)
                if (n < 0) break
                if (buf.position() > 0 && buf.array().take(buf.position()).contains('\n'.code.toByte())) break
                if (!buf.hasRemaining()) break
                if (n == 0) Thread.sleep(15)
            }
            val text = String(buf.array(), 0, buf.position()).lineSequence().firstOrNull()?.trim()
            return text?.takeIf { it.isNotEmpty() }
        }

        private fun openLock(dir: File): Pair<FileChannel, FileLock?> {
            dir.mkdirs()
            val ch = FileChannel.open(lockFile(dir).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val l = try { ch.tryLock() } catch (_: OverlappingFileLockException) { null } // тот же процесс уже держит замок
            return ch to l
        }

        /**
         * Берёт замок. Замок занят другим процессом — null. Если замок взят, поднимает сокет (прежний мёртвый файл сокета удаляется:
         * раз замок наш, живого владельца нет) и обслуживает команды через [handler] в отдельном потоке.
         */
        fun acquire(dir: File = Paths.runDir, handler: (IpcCommand) -> String): SingleInstance? {
            val (ch, l) = openLock(dir)
            if (l == null) { try { ch.close() } catch (_: Exception) { }; return null }
            val sock = sockFile(dir)
            var server: ServerSocketChannel? = null
            var err: String? = null
            try {
                sock.delete()
                server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
                server.bind(UnixDomainSocketAddress.of(sock.toPath()))
                try { Files.setPosixFilePermissions(sock.toPath(), PosixFilePermissions.fromString("rw-------")) } catch (_: Exception) { }
            } catch (e: Exception) {
                err = "сокет ${sock.absolutePath} не создан: ${e.message ?: e.javaClass.simpleName}"
                try { server?.close() } catch (_: Exception) { }
                server = null
            }
            return SingleInstance(sock, ch, l, server, err).also { it.startServing(handler) }
        }

        /** Только проверка: держит ли кто-то замок (сразу отпускаем, если он свободен). */
        fun isRunning(dir: File = Paths.runDir): Boolean {
            val (ch, l) = openLock(dir)
            return try { if (l == null) true else { l.release(); false } } finally { try { ch.close() } catch (_: Exception) { } }
        }

        /** Передаёт [cmd] работающему экземпляру и ждёт ответ не дольше [timeoutMs] (сокет может ещё подниматься — пробуем повторно). */
        fun send(cmd: IpcCommand, dir: File = Paths.runDir, timeoutMs: Long = 2_000): SendResult {
            if (!isRunning(dir)) return SendResult.NotRunning
            val deadline = System.currentTimeMillis() + timeoutMs
            val addr = UnixDomainSocketAddress.of(sockFile(dir).toPath())
            while (System.currentTimeMillis() < deadline) {
                try {
                    SocketChannel.open(StandardProtocolFamily.UNIX).use { c ->
                        c.connect(addr)
                        c.write(ByteBuffer.wrap((cmd.wire + "\n").toByteArray()))
                        val reply = readLine(c, maxOf(200L, deadline - System.currentTimeMillis()))
                        return if (reply != null) SendResult.Answered(reply) else SendResult.NoAnswer
                    }
                } catch (_: Exception) {
                    Thread.sleep(100)
                }
            }
            return SendResult.NoAnswer
        }
    }
}
