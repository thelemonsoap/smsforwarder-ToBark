package com.lanbing.smsforwarder.localsend

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import org.robolectric.shadows.ShadowContentResolver

/** Each Robolectric test has a new data directory; AndroidX otherwise caches the previous path. */
internal fun registerReceivedFileProvider(context: Context) {
    val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (cache.get(null) as MutableMap<*, *>).clear()
    val authority = context.packageName + ".localsend.files"
    val info = checkNotNull(context.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA))
    val provider = FileProvider().apply { attachInfo(context, info) }
    ShadowContentResolver.registerProviderInternal(authority, provider)
}
