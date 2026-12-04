package com.slideindex.app.gesture

import android.content.Intent
import android.os.Parcel
import android.util.Base64

/**
 * 完整 [Intent] 的字符串编码（`pi:` + Base64(Parcel 字节)）。
 *
 * [Intent.toUri] 只带 component / action / dataUri 这些"壳"，**不携带 extras**。
 * MacroDroid、Tasker 这类应用的「快捷方式」= 显式组件 + 动作参数（参数全在 extras 里），
 * 一旦转成 URI，启动时就只剩打开主界面 —— 真机反馈：宏快捷方式只打开应用、不执行宏。
 *
 * 这里把整个 Intent 用 Parcel 序列化再 Base64，extras 原样保留。
 * 前缀 `pi:` 让所有"存 intent 字符串"的调用方能一眼判断并优先解析。
 */
object IntentParcelCodec {
    private const val PREFIX = "pi:"

    fun isParcelPayload(raw: String): Boolean = raw.startsWith(PREFIX)

    fun encode(intent: Intent): String? = runCatching {
        val parcel = Parcel.obtain()
        try {
            intent.writeToParcel(parcel, 0)
            PREFIX + Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP)
        } finally {
            parcel.recycle()
        }
    }.getOrNull()

    fun decode(raw: String): Intent? {
        if (!isParcelPayload(raw)) return null
        return runCatching {
            val bytes = Base64.decode(raw.removePrefix(PREFIX), Base64.NO_WRAP)
            val parcel = Parcel.obtain()
            try {
                parcel.unmarshall(bytes, 0, bytes.size)
                parcel.setDataPosition(0)
                Intent.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
        }.getOrNull()
    }

    /**
     * 执行入口统一用它：`pi:` 走 Parcel（保留 extras），其它按旧 URI 规则解析。
     * 两种都解析失败时返回 null（调用方按原逻辑跳过 / 兜底）。
     */
    fun parse(raw: String): Intent? =
        if (isParcelPayload(raw)) decode(raw)
        else runCatching { Intent.parseUri(raw, Intent.URI_INTENT_SCHEME) }.getOrNull()
}
