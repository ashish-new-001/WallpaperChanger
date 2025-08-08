package com.example.wallpaperchanger

import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.*
import java.io.IOException
import java.io.InputStream
import java.util.*
import kotlin.random.Random
import androidx.core.net.toUri
import okhttp3.MediaType.Companion.toMediaTypeOrNull

class WallpaperChangeReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "WallpaperChangeReceiver"
        private const val HUGGING_FACE_API_URL = "https://api-inference.huggingface.co/models/openai/clip-vit-base-patch32"
        private const val HUGGING_FACE_API_TOKEN = "YOUR_HUGGINGFACE_API_TOKEN_HERE"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        Log.d(TAG, "WallpaperChangeReceiver triggered")

        val prefs = context.getSharedPreferences("wallpaper_prefs", Context.MODE_PRIVATE)
        val folderUriString = prefs.getString(MainActivity.KEY_FOLDER_URI, null)
        if (folderUriString.isNullOrEmpty()) {
            Log.e(TAG, "No folder URI saved, skipping wallpaper change")
            return
        }

        val folderUri = folderUriString.toUri()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val imageUri = pickRandomImage(context, folderUri)
                if (imageUri != null) {
                    Log.d(TAG, "Selected image: $imageUri")

                    // Optionally, call Hugging Face CLIP here to get embedding
                    val embedding = fetchCLIPEmbedding(context, imageUri)
                    Log.d(TAG, "Received embedding: ${embedding?.take(10)}...")

                    // Set wallpaper
                    val inputStream = context.contentResolver.openInputStream(imageUri)
                    val wallpaperManager = WallpaperManager.getInstance(context)
                    wallpaperManager.setStream(inputStream)
                    inputStream?.close()
                    Log.d(TAG, "Wallpaper set successfully")
                } else {
                    Log.e(TAG, "No image found in selected folder")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error setting wallpaper: ${e.message}", e)
            }
        }
    }

    private fun pickRandomImage(context: Context, folderUri: Uri): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(folderUri, DocumentsContract.getTreeDocumentId(folderUri))
        val cursor: Cursor? = context.contentResolver.query(childrenUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
        cursor ?: return null

        val imageUris = mutableListOf<Uri>()
        cursor.use {
            while (it.moveToNext()) {
                val docId = it.getString(0)
                val mimeType = it.getString(1)
                if (mimeType.startsWith("image/")) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(folderUri, docId)
                    imageUris.add(docUri)
                }
            }
        }

        if (imageUris.isEmpty()) return null
        return imageUris[Random.nextInt(imageUris.size)]
    }

    private fun fetchCLIPEmbedding(context: Context, imageUri: Uri): String? {
        val client = OkHttpClient()

        // Read the image bytes
        val inputStream: InputStream? = context.contentResolver.openInputStream(imageUri)
        val bytes = inputStream?.readBytes()
        inputStream?.close()

        if (bytes == null) {
            Log.e(TAG, "Unable to read image bytes")
            return null
        }

        // Prepare POST request to Hugging Face API
        val mediaType = "application/octet-stream".toMediaTypeOrNull()
        val body = RequestBody.create(mediaType, bytes)

        val request = Request.Builder()
            .url(HUGGING_FACE_API_URL)
            .addHeader("Authorization", "Bearer $HUGGING_FACE_API_TOKEN")
            .post(body)
            .build()

        try {
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                Log.e(TAG, "Hugging Face API call failed with code: ${response.code}")
                return null
            }
            val responseBody = response.body?.string()
            return responseBody
        } catch (e: IOException) {
            Log.e(TAG, "Hugging Face API call failed: ${e.message}")
        }

        return null
    }
}
