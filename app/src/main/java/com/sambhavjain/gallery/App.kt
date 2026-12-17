package com.sambhavjain.gallery

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache

class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Look.init()
        Favs.init(this)
        SafetyShrink.clean(this)
        val h = Handler(Looper.getMainLooper())
        contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, object : ContentObserver(h) {
            override fun onChange(selfChange: Boolean, uri: Uri?) { MediaRepo.refresh(this@App, 600) }
        })
        contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, object : ContentObserver(h) {
            override fun onChange(selfChange: Boolean, uri: Uri?) { MediaRepo.refresh(this@App, 600) }
        })
        // vault lock when the app goes to the background (after the user's chosen grace period) and on screen off
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) { VaultSession.onBackground(this@App) }
            override fun onStart(owner: LifecycleOwner) { VaultSession.onForeground() }
        })
        registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, i: android.content.Intent?) { VaultSession.lock() }
        }, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(ThumbKeyer()); add(ThumbFetcher.Factory()); add(VaultThumbKeyer()); add(VaultThumbFetcher.Factory()) }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.22).build() }
        .diskCache(null)                         // never write decoded pictures (vault ones included) to disk
        .crossfade(false)
        .allowRgb565(true)
        .build()
}

/** Simple settings (nothing secret lives here). */
object Prefs {
    private lateinit var sp: SharedPreferences
    fun init(c: Context) { sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE); cols = sp.getInt("cols", 4); dynamic = sp.getBoolean("dyn", false) }
    private var cols by mutableStateOf(4)
    private var dynamic by mutableStateOf(false)
    var gridCols: Int
        get() = cols
        set(v) { cols = v.coerceIn(2, 7); sp.edit().putInt("cols", cols).apply() }
    var dynamicColor: Boolean
        get() = dynamic
        set(v) { dynamic = v; sp.edit().putBoolean("dyn", v).apply() }
    fun int(k: String, d: Int) = sp.getInt(k, d)
    fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    fun bool(k: String, d: Boolean) = sp.getBoolean(k, d)
    fun put(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    fun str(k: String): String? = sp.getString(k, null)
    fun put(k: String, v: String?) = sp.edit().putString(k, v).apply()
}

/** Favourites kept inside the app (no system dialog each time). */
object Favs {
    private lateinit var sp: SharedPreferences
    var ids by mutableStateOf(emptySet<Long>())
        private set
    fun init(c: Context) {
        sp = c.getSharedPreferences("favs", Context.MODE_PRIVATE)
        ids = sp.getStringSet("ids", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
    }
    fun toggle(id: Long) { set(id, id !in ids) }
    fun set(id: Long, fav: Boolean) {
        ids = if (fav) ids + id else ids - id
        sp.edit().putStringSet("ids", ids.map { it.toString() }.toSet()).apply()
    }
    fun setAll(list: Collection<Long>, fav: Boolean) {
        ids = if (fav) ids + list else ids - list.toSet()
        sp.edit().putStringSet("ids", ids.map { it.toString() }.toSet()).apply()
    }
}
