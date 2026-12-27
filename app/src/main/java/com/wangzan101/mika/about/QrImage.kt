package com.wangzan101.mika.about

import android.content.Context
import com.wangzan101.mika.R
import com.wangzan101.mika.media.MediaStoreWriter

/** 作者的微信二维码(随 App 打包,换码只换 res/drawable-nodpi/wechat_qr.jpg)。 */
object QrImage {
    val RES = R.drawable.wechat_qr
    private const val FILE_NAME = "Mika-author-wechat.jpg"

    /**
     * 存进相册的 Pictures/Mika。经 MediaStore 写自己新建的图片不要存储权限(安卓 10 起如此,Mika 最低支持安卓 11)。
     * 写完前标成待定,别的 App 看不到半张图;失败时删掉那一条。
     */
    fun saveToPictures(context: Context): Boolean = runCatching {
        MediaStoreWriter.pictures(context).write(FILE_NAME, "image/jpeg") { out ->
            context.resources.openRawResource(RES).use { it.copyTo(out) }
        }
        true
    }.getOrDefault(false)
}
