package com.tyranor.next.core.engine.ocs2

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 在内存里拼一张最小的 ISO 9660 / Joliet 光盘，路径用 `/` 分隔，目录自动补全。 */
internal class TestDiscImage(
    private val joliet: Boolean = true,
    private val systemId: String = "",
) {
    private class Node(val name: String, val data: ByteArray?) {
        val children = LinkedHashMap<String, Node>()
        var sector = 0
        var size = 0
    }

    private val root = Node("", null)

    fun file(path: String, data: ByteArray): TestDiscImage = apply {
        val parts = path.split('/')
        val parent = parts.dropLast(1).fold(root) { node, name -> node.children.getOrPut(name) { Node(name, null) } }
        parent.children[parts.last()] = Node(parts.last(), data)
    }

    /** 用户数据扇区连续排列的镜像内容。 */
    fun build(): ByteArray {
        var next = 20
        fun allocate(node: Node) {
            node.size = node.data?.size ?: SECTOR
            node.sector = next
            next += maxOf(1, (node.size + SECTOR - 1) / SECTOR)
            node.children.values.forEach(::allocate)
        }
        allocate(root)
        val image = ByteBuffer.allocate(next * SECTOR).order(ByteOrder.LITTLE_ENDIAN)
        fun descriptor(sector: Int, type: Int) {
            image.position(sector * SECTOR)
            image.put(type.toByte()).put("CD001".toByteArray()).put(1)
            if (type == 255) return
            image.position(sector * SECTOR + 8)
            image.put(systemId.padEnd(32).toByteArray())
            if (type == 2) {
                image.position(sector * SECTOR + 88)
                image.put("%/E".toByteArray())
            }
            image.position(sector * SECTOR + 156)
            image.put(record(byteArrayOf(0), root))
        }
        descriptor(16, 1)
        if (joliet) descriptor(17, 2)
        descriptor(if (joliet) 18 else 17, 255)
        fun write(node: Node) {
            image.position(node.sector * SECTOR)
            if (node.data != null) {
                image.put(node.data)
                return
            }
            image.put(record(byteArrayOf(0), node)).put(record(byteArrayOf(1), node))
            node.children.values.forEach { child ->
                val name = if (child.data == null) child.name else "${child.name};1"
                image.put(record(name.toByteArray(if (joliet) Charsets.UTF_16BE else charset("windows-31j")), child))
            }
            node.children.values.forEach(::write)
        }
        write(root)
        return image.array()
    }

    /** 转成带同步头与校验区的 CD 原始扇区。 */
    fun buildRaw(stride: Int, dataOffset: Int): ByteArray {
        val cooked = build()
        val raw = ByteArray(cooked.size / SECTOR * stride) { 0x5a }
        for (sector in 0 until cooked.size / SECTOR) {
            cooked.copyInto(raw, sector * stride + dataOffset, sector * SECTOR, (sector + 1) * SECTOR)
        }
        return raw
    }

    private fun record(name: ByteArray, node: Node): ByteArray {
        val length = (33 + name.size + 1) / 2 * 2
        return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(length.toByte()).put(0).putInt(node.sector)
            position(10)
            putInt(node.size)
            put(25, if (node.data == null) 2 else 0)
            put(32, name.size.toByte())
            position(33)
            put(name)
        }.array()
    }

    companion object {
        const val SECTOR = 2048
        fun kif(size: Int): ByteArray = ByteArray(size) { (it % 251).toByte() }.also { "KIF\u0000".toByteArray().copyInto(it) }

        /** 数据放在 [prefix] 目录下的标准 CatSystem2 光盘。 */
        fun catSystem2(prefix: String = "setup/", joliet: Boolean = true): TestDiscImage = TestDiscImage(joliet)
            .file("autorun.inf", byteArrayOf(1))
            .file("DirectX/dsetup.dll", byteArrayOf(1))
            .file("${prefix}cs2.exe", ByteArray(5000) { 7 })
            .file("${prefix}scene.int", kif(6000))
            .file("${prefix}image.int", kif(SECTOR))
            .file("${prefix}config/startup.xml", "<document/>".toByteArray())
            .file("${prefix}install.dfn", "#INIT\r\ntitle\t\t\"初恋:テスト\"\r\n".toByteArray(charset("windows-31j")))

        fun File.withBytes(bytes: ByteArray): File = apply { writeBytes(bytes) }
    }
}
