package com.mohamedt.streamforge.library

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.MainActivity

/** Links from notifications, home screen widgets and the Google TV row into the app. */
object DeepLink {
    private const val SCHEME = "streamforge"

    /** Library key of a title to resume, until the UI does it. */
    var resumeKey by mutableStateOf<String?>(null)
    /** Channel to tune, until the UI does it (the channel list may still be loading). */
    var channelId by mutableStateOf<Long?>(null)

    /** Words to look for, from the TV's assistant; empty just opens the search page. */
    var search by mutableStateOf<String?>(null)

    fun resumeUri(key: String): Uri = Uri.Builder().scheme(SCHEME).authority("resume").appendQueryParameter("key", key).build()

    fun resume(context: Context, key: String): Intent = open(context, resumeUri(key))

    fun channel(context: Context, id: Long): Intent =
        open(context, Uri.Builder().scheme(SCHEME).authority("channel").appendQueryParameter("id", id.toString()).build())

    private fun open(context: Context, uri: Uri) = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** True when the intent is one of these links. */
    fun handle(intent: Intent?): Boolean {
        if (intent?.action == Intent.ACTION_SEARCH || intent?.action == "com.google.android.gms.actions.SEARCH_ACTION") {
            search = intent.getStringExtra(SearchManager.QUERY).orEmpty()
            return true
        }
        val data = intent?.data ?: return false
        if (data.scheme != SCHEME) return false
        when (data.host) {
            "resume" -> resumeKey = data.getQueryParameter("key")
            "channel" -> channelId = data.getQueryParameter("id")?.toLongOrNull()
        }
        return true
    }
}
