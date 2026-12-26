package cn.a10miaomiao.bilimiao.download

import java.io.File

/**
 * 原子写入文本文件：先写临时文件再重命名，避免读取方看到半截 JSON。
 *
 * Unix/Android 上 rename 会原子替换已有文件；Windows 上 rename 到已存在文件会失败，
 * 此时退化为先删除再重命名。
 */
internal fun writeTextAtomic(file: File, text: String) {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, "${file.name}.tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(file)) {
        file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }
}

/** 原子写入二进制文件（用于弹幕 XML 等）。 */
internal fun writeBytesAtomic(file: File, bytes: ByteArray) {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, "${file.name}.tmp")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(file)) {
        file.delete()
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
    }
}
