package com.example.wallpaperchanger

import android.app.WallpaperManager
import android.content.Context
import android.net.Uri
// import android.provider.DocumentsContract // Not directly needed if only using DocumentFile
import android.util.Log
import androidx.compose.ui.input.key.type
// import androidx.compose.ui.input.key.type // Unused import
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.Data // <-- Make sure this is imported if not already for inputData
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.io.IOException
import java.io.InputStream

class WallpaperChangeWorker(
    private val appContext: Context,
    workerParams: WorkerParameters // inputData is accessed via workerParams.inputData
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "WallpaperChangeWorker"
        private const val HUGGING_FACE_API_URL = "https://api-inference.huggingface.co/models/openai/clip-vit-base-patch32"
        // REMOVE: private const val HUGGING_FACE_API_TOKEN = "YOUR_HUGGINGFACE_API_TOKEN_HERE"
    }

    override suspend fun doWork(): Result {
        Log.i(TAG, "WallpaperChangeWorker started.")

        // --- Fetch Folder URI AND API Token from inputData ---
        val folderUriString = inputData.getString(MainActivity.KEY_FOLDER_URI)
        val apiToken = inputData.getString(MainActivity.KEY_HUGGING_FACE_TOKEN) // Can be null

        if (folderUriString.isNullOrEmpty()) {
            Log.e(TAG, "No folder URI found in inputData. Skipping wallpaper change.")
            return Result.failure() // If folder URI is essential, this should be a failure.
        }
        Log.d(TAG, "Folder URI from inputData: $folderUriString")
        if (apiToken.isNullOrBlank()) {
            Log.w(TAG, "No API token provided in inputData. Embedding will be skipped.")
        } else {
            Log.d(TAG, "API Token provided in inputData.")
        }

        return withContext(Dispatchers.IO) {
            val folderUri = folderUriString.toUri()

            try {
                val persistedPermissions = appContext.contentResolver.persistedUriPermissions
                if (persistedPermissions.none { it.uri == folderUri && it.isReadPermission }) {
                    Log.e(TAG, "Read permission for folder URI $folderUri not found or lost in worker.")
                    return@withContext Result.failure()
                }

                val imageUri = pickRandomImageUsingDocumentFile(appContext, folderUri)
                if (imageUri != null) {
                    Log.d(TAG, "Worker selected image: $imageUri")

                    // Pass the retrieved apiToken to fetchCLIPEmbedding
                    val embedding = fetchCLIPEmbedding(appContext, imageUri, apiToken)
                    Log.d(TAG, "Worker received embedding: ${embedding?.take(10)}...")

                    appContext.contentResolver.openInputStream(imageUri)?.use { inputStream ->
                        val wallpaperManager = WallpaperManager.getInstance(appContext)
                        wallpaperManager.setStream(inputStream)
                        Log.i(TAG, "Wallpaper set successfully by worker to image: $imageUri")
                        return@withContext Result.success()
                    } ?: run {
                        Log.e(TAG, "Failed to open input stream for image: $imageUri")
                        return@withContext Result.failure()
                    }
                } else {
                    Log.w(TAG, "No image found in selected folder by worker: $folderUri")
                    return@withContext Result.success()
                }
            } catch (e: SecurityException) {
                Log.e(TAG, "SecurityException in WallpaperChangeWorker for $folderUri", e)
                return@withContext Result.failure()
            } catch (e: IOException) {
                Log.e(TAG, "IOException in WallpaperChangeWorker for $folderUri", e)
                return@withContext Result.failure()
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected error in WallpaperChangeWorker for $folderUri", e)
                return@withContext Result.failure()
            }
        }
    }

    private fun pickRandomImageUsingDocumentFile(context: Context, folderTreeUri: Uri): Uri? {
        val documentTree = DocumentFile.fromTreeUri(context, folderTreeUri)
        if (documentTree == null || !documentTree.isDirectory || !documentTree.canRead()) {
            Log.e(TAG, "Failed to get DocumentFile tree, not a directory, or cannot read: $folderTreeUri")
            return null
        }
        val filesList = documentTree.listFiles() // Consider null check if listFiles can return null
        if (filesList.isNullOrEmpty()){
            Log.w(TAG, "No files (or null list) found in $folderTreeUri")
            return null
        }
        val imageFiles = filesList.filter { file ->
            file.isFile && file.canRead() && (
                    file.type?.startsWith("image/", ignoreCase = true) == true ||
                            file.name?.endsWith(".jpg", ignoreCase = true) == true ||
                            file.name?.endsWith(".jpeg", ignoreCase = true) == true ||
                            file.name?.endsWith(".png", ignoreCase = true) == true
                    )
        }
        if (imageFiles.isEmpty()) {
            Log.w(TAG, "No readable image files found in $folderTreeUri")
            return null
        }
        return imageFiles.random().uri
    }

    // Modify fetchCLIPEmbedding to accept the token as a parameter
    private fun fetchCLIPEmbedding(context: Context, imageUri: Uri, apiToken: String?): String? {
        // Use the passed apiToken
        if (apiToken.isNullOrBlank()) { // Check if blank or null
            Log.w(TAG, "Hugging Face API token is not provided or is blank. Skipping embedding.")
            return null
        }

        val client = OkHttpClient()
        try {
            context.contentResolver.openInputStream(imageUri)?.use { inputStream ->
                val bytes = inputStream.readBytes()
                if (bytes.isEmpty()) {
                    Log.e(TAG, "Image bytes are empty for $imageUri.")
                    return null
                }

                val mediaType = "application/octet-stream".toMediaTypeOrNull()
                val body = RequestBody.create(mediaType, bytes)
                val request = Request.Builder()
                    .url(HUGGING_FACE_API_URL)
                    .addHeader("Authorization", "Bearer $apiToken") // Use the passed token
                    .post(body)
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e(
                            TAG,
                            "Hugging Face API call failed: ${response.code} - ${response.message}. Body: ${response.body?.string()}"
                        )
                        return null
                    }
                    return response.body?.string()
                }
            } ?: run {
                Log.e(TAG, "Unable to open input stream for image bytes from $imageUri for embedding.")
                return null
            }
        } catch (e: IOException) {
            Log.e(TAG, "Hugging Face API call (or image read) failed with IOException: ${e.message}", e)
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error during CLIP embedding for $imageUri: ${e.message}", e)
        }
        return null
    }
}



//package com.example.wallpaperchanger
//
//import android.app.WallpaperManager
//import android.content.Context
//import android.net.Uri
//import android.provider.DocumentsContract
//import android.util.Log
//import androidx.compose.ui.input.key.type
//import androidx.core.net.toUri
//import androidx.documentfile.provider.DocumentFile
//import androidx.work.CoroutineWorker
//import androidx.work.WorkerParameters // Removed Data import as we'll rely on SharedPreferences
//import kotlinx.coroutines.Dispatchers
//import kotlinx.coroutines.withContext
//import okhttp3.*
//import okhttp3.MediaType.Companion.toMediaTypeOrNull
//import java.io.IOException
//import java.io.InputStream
//
//class WallpaperChangeWorker(
//    private val appContext: Context,
//    workerParams: WorkerParameters
//) : CoroutineWorker(appContext, workerParams) {
//
//    companion object {
//        private const val TAG = "WallpaperChangeWorker"
//        private const val HUGGING_FACE_API_URL = "https://api-inference.huggingface.co/models/openai/clip-vit-base-patch32"
//        // IMPORTANT: Store this securely! Not in version control.
//        private const val HUGGING_FACE_API_TOKEN = "YOUR_HUGGINGFACE_API_TOKEN_HERE"
//    }
//
//    override suspend fun doWork(): Result {
//        Log.i(TAG, "WallpaperChangeWorker started.")
//
//        // --- Fetch Folder URI from SharedPreferences ---
//        val prefs = appContext.getSharedPreferences("wallpaper_prefs", Context.MODE_PRIVATE)
//        val folderUriString = prefs.getString(MainActivity.KEY_FOLDER_URI, null)
//
//        if (folderUriString.isNullOrEmpty()) {
//            Log.e(TAG, "No folder URI found in SharedPreferences. Skipping wallpaper change.")
//            // Consider if this is a permanent failure or if the work should be tried later
//            // If the user clears the folder setting, this is expected.
//            return Result.success() // Or Result.failure() if this is a critical error state
//        }
//        Log.d(TAG, "Folder URI from SharedPreferences: $folderUriString")
//
//        return withContext(Dispatchers.IO) {
//            val folderUri = folderUriString.toUri() // Use toUri() extension for safety
//
//            try {
//                // Optional: Check persisted permissions here
//                val persistedPermissions = appContext.contentResolver.persistedUriPermissions
//                if (persistedPermissions.none { it.uri == folderUri && it.isReadPermission }) {
//                    Log.e(TAG, "Read permission for folder URI $folderUri not found or lost in worker.")
//                    return@withContext Result.failure() // Critical failure
//                }
//
//                val imageUri = pickRandomImageUsingDocumentFile(appContext, folderUri)
//                if (imageUri != null) {
//                    Log.d(TAG, "Worker selected image: $imageUri")
//
//                    val embedding = fetchCLIPEmbedding(appContext, imageUri)
//                    Log.d(TAG, "Worker received embedding: ${embedding?.take(10)}...")
//
//                    appContext.contentResolver.openInputStream(imageUri)?.use { inputStream ->
//                        val wallpaperManager = WallpaperManager.getInstance(appContext)
//                        wallpaperManager.setStream(inputStream)
//                        Log.i(TAG, "Wallpaper set successfully by worker to image: $imageUri")
//                        return@withContext Result.success()
//                    } ?: run {
//                        Log.e(TAG, "Failed to open input stream for image: $imageUri")
//                        return@withContext Result.failure()
//                    }
//                } else {
//                    Log.w(TAG, "No image found in selected folder by worker: $folderUri")
//                    return@withContext Result.success() // No image is not a worker failure
//                }
//            } catch (e: SecurityException) {
//                Log.e(TAG, "SecurityException in WallpaperChangeWorker for $folderUri", e)
//                return@withContext Result.failure()
//            } catch (e: IOException) {
//                Log.e(TAG, "IOException in WallpaperChangeWorker for $folderUri", e)
//                // IOExceptions could be transient, consider retry.
//                // For now, failure to avoid repeated immediate retries if it's a persistent file issue.
//                return@withContext Result.failure()
//            } catch (e: Exception) {
//                Log.e(TAG, "Unexpected error in WallpaperChangeWorker for $folderUri", e)
//                return@withContext Result.failure()
//            }
//        }
//    }
//
//    // ... (pickRandomImageUsingDocumentFile and fetchCLIPEmbedding methods remain the same)
//    // pickRandomImageUsingDocumentFile method from previous response
//    private fun pickRandomImageUsingDocumentFile(context: Context, folderTreeUri: Uri): Uri? {
//        val documentTree = DocumentFile.fromTreeUri(context, folderTreeUri)
//        if (documentTree == null || !documentTree.isDirectory || !documentTree.canRead()) { // Added canRead()
//            Log.e(TAG, "Failed to get DocumentFile tree, not a directory, or cannot read: $folderTreeUri")
//            return null
//        }
//
//        val imageFiles = documentTree.listFiles().filter { file ->
//            file.isFile && file.canRead() && ( // Added file.canRead()
//                    file.type?.startsWith("image/", ignoreCase = true) == true ||
//                            file.name?.endsWith(".jpg", ignoreCase = true) == true ||
//                            file.name?.endsWith(".jpeg", ignoreCase = true) == true ||
//                            file.name?.endsWith(".png", ignoreCase = true) == true
//                    )
//        }
//
//        if (imageFiles.isEmpty()) {
//            Log.w(TAG, "No readable image files found in $folderTreeUri")
//            return null
//        }
//        return imageFiles.random().uri
//    }
//
//    // fetchCLIPEmbedding method from previous response
//    private fun fetchCLIPEmbedding(context: Context, imageUri: Uri): String? {
//        if (HUGGING_FACE_API_TOKEN == "YOUR_HUGGINGFACE_API_TOKEN_HERE" || HUGGING_FACE_API_TOKEN.isBlank()) {
//            Log.w(TAG, "Hugging Face API token is not set or is blank. Skipping embedding.")
//            return null
//        }
//
//        val client = OkHttpClient()
//        // It's good practice to close the InputStream. Kotlin's 'use' does this automatically.
//        try {
//            context.contentResolver.openInputStream(imageUri)?.use { inputStream ->
//                val bytes = inputStream.readBytes()
//                if (bytes.isEmpty()) {
//                    Log.e(TAG, "Image bytes are empty for $imageUri.")
//                    return null
//                }
//
//                val mediaType = "application/octet-stream".toMediaTypeOrNull()
//                val body = RequestBody.create(mediaType, bytes)
//                val request = Request.Builder()
//                    .url(HUGGING_FACE_API_URL)
//                    .addHeader("Authorization", "Bearer $HUGGING_FACE_API_TOKEN")
//                    .post(body)
//                    .build()
//
//                client.newCall(request).execute().use { response ->
//                    if (!response.isSuccessful) {
//                        Log.e(
//                            TAG,
//                            "Hugging Face API call failed: ${response.code} - ${response.message}. Body: ${response.body?.string()}"
//                        )
//                        return null
//                    }
//                    return response.body?.string()
//                }
//            } ?: run {
//                Log.e(TAG, "Unable to open input stream for image bytes from $imageUri for embedding.")
//                return null
//            }
//        } catch (e: IOException) {
//            Log.e(TAG, "Hugging Face API call (or image read) failed with IOException: ${e.message}", e)
//        } catch (e: Exception) {
//            Log.e(TAG, "Unexpected error during CLIP embedding for $imageUri: ${e.message}", e)
//        }
//        return null
//    }
//}




//package com.example.wallpaperchanger
//
//import android.app.WallpaperManager
//import android.content.Context
//// import android.database.Cursor // Not directly used in this version of pickRandomImage
//import android.net.Uri
//import android.provider.DocumentsContract // Keep this for pickRandomImage
//import android.util.Log
//import androidx.compose.ui.input.key.type
//import androidx.core.net.toUri // Keep this if used, though Uri.parse is also fine
//import androidx.documentfile.provider.DocumentFile // <<--- IMPORT DOCUMENTFILE
//import androidx.work.CoroutineWorker
//import androidx.work.Data // Keep for inputData access
//import androidx.work.WorkerParameters
//import kotlinx.coroutines.Dispatchers
//import kotlinx.coroutines.withContext
//import okhttp3.*
//import okhttp3.MediaType.Companion.toMediaTypeOrNull
//import java.io.IOException
//import java.io.InputStream
//// No direct Random needed if using List.random()
//
//class WallpaperChangeWorker(
//    private val appContext: Context, // Renamed from context to appContext for clarity
//    workerParams: WorkerParameters
//) : CoroutineWorker(appContext, workerParams) {
//
//    companion object {
//        private const val TAG = "WallpaperChangeWorker"
//        private const val HUGGING_FACE_API_URL = "https://api-inference.huggingface.co/models/openai/clip-vit-base-patch32"
//        private const val HUGGING_FACE_API_TOKEN = "YOUR_HUGGINGFACE_API_TOKEN_HERE" // IMPORTANT: Store this securely!
//    }
//
//    override suspend fun doWork(): Result { // Explicit return type for clarity
//        // <<--- GET FOLDER URI FROM INPUT DATA --- >>
//        val folderUriString = inputData.getString(MainActivity.KEY_FOLDER_URI)
//
//        if (folderUriString.isNullOrEmpty()) {
//            Log.e(TAG, "No folder URI passed in inputData, skipping wallpaper change.")
//            return Result.failure()
//        }
//        Log.i(TAG, "WallpaperChangeWorker started. Folder URI from inputData: $folderUriString")
//
//        return withContext(Dispatchers.IO) {
//            val folderUri = Uri.parse(folderUriString) // folderUriString is now guaranteed not null/empty
//
//            try {
//                // Optional: Check persisted permissions here if you suspect issues
//                val persistedPermissions = appContext.contentResolver.persistedUriPermissions
//                if (persistedPermissions.none { it.uri == folderUri && it.isReadPermission }) {
//                    Log.e(TAG, "Read permission for folder URI $folderUri not found or lost in worker.")
//                    return@withContext Result.failure()
//                }
//
//
//                val imageUri = pickRandomImageUsingDocumentFile(appContext, folderUri) // Switched to DocumentFile version
//                if (imageUri != null) {
//                    Log.d(TAG, "Worker selected image: $imageUri")
//
//                    val embedding = fetchCLIPEmbedding(appContext, imageUri) // Pass appContext
//                    Log.d(TAG, "Worker received embedding: ${embedding?.take(10)}...")
//
//                    appContext.contentResolver.openInputStream(imageUri)?.use { inputStream ->
//                        val wallpaperManager = WallpaperManager.getInstance(appContext)
//                        wallpaperManager.setStream(inputStream)
//                        Log.i(TAG, "Wallpaper set successfully by worker to image: $imageUri")
//                        return@withContext Result.success()
//                    } ?: run {
//                        Log.e(TAG, "Failed to open input stream for image: $imageUri")
//                        return@withContext Result.failure()
//                    }
//                } else {
//                    Log.w(TAG, "No image found in selected folder by worker: $folderUri")
//                    // If no image is found, it might not be a "failure" of the worker,
//                    // but rather a state of the folder. Success means the worker completed its check.
//                    return@withContext Result.success()
//                }
//            } catch (e: SecurityException) {
//                Log.e(TAG, "SecurityException in WallpaperChangeWorker for $folderUri", e)
//                return@withContext Result.failure() // Permissions issue
//            } catch (e: IOException) {
//                Log.e(TAG, "IOException in WallpaperChangeWorker for $folderUri", e)
//                return@withContext Result.failure() // File read/write issue
//            } catch (e: Exception) {
//                Log.e(TAG, "Error in WallpaperChangeWorker for $folderUri: ${e.message}", e)
//                // Consider Result.retry() if it's a transient issue (e.g., network for Hugging Face)
//                // For file system issues, failure is usually more appropriate.
//                return@withContext Result.failure()
//            }
//        }
//    }
//
//    // Version of pickRandomImage using DocumentFile for better compatibility and ease of use
//    private fun pickRandomImageUsingDocumentFile(context: Context, folderTreeUri: Uri): Uri? {
//        val documentTree = DocumentFile.fromTreeUri(context, folderTreeUri)
//        if (documentTree == null || !documentTree.isDirectory) {
//            Log.e(TAG, "Failed to get DocumentFile tree or not a directory: $folderTreeUri")
//            return null
//        }
//
//        val imageFiles = documentTree.listFiles().filter { file ->
//            file.isFile && (
//                    file.type?.startsWith("image/", ignoreCase = true) == true ||
//                            // Add specific extensions if MIME type isn't always reliable or for non-standard images
//                            file.name?.endsWith(".jpg", ignoreCase = true) == true ||
//                            file.name?.endsWith(".jpeg", ignoreCase = true) == true ||
//                            file.name?.endsWith(".png", ignoreCase = true) == true
//                    )
//        }
//
//        return if (imageFiles.isNotEmpty()) imageFiles.random().uri else null
//    }
//
//
//    // This logic is from your WallpaperChangeReceiver - seems okay but pass context
//    private fun pickRandomImage(context: Context, folderUri: Uri): Uri? {
//        val imageUris = mutableListOf<Uri>()
//        val contentResolver = context.contentResolver
//        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
//            folderUri,
//            DocumentsContract.getTreeDocumentId(folderUri)
//        )
//
//        contentResolver.query(
//            childrenUri,
//            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE),
//            null,
//            null,
//            null
//        )?.use { cursor ->
//            val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
//            val mimeTypeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
//
//            while (cursor.moveToNext()) {
//                val docId = cursor.getString(idColumn)
//                val mimeType = cursor.getString(mimeTypeColumn)
//                if (mimeType != null && mimeType.startsWith("image/", ignoreCase = true)) { // ignoreCase for robustness
//                    val documentUri = DocumentsContract.buildDocumentUriUsingTree(folderUri, docId)
//                    imageUris.add(documentUri)
//                }
//            }
//        }
//        return if (imageUris.isNotEmpty()) imageUris.random() else null
//    }
//
//    private fun fetchCLIPEmbedding(context: Context, imageUri: Uri): String? { // Pass context
//        if (HUGGING_FACE_API_TOKEN == "YOUR_HUGGINGFACE_API_TOKEN_HERE") {
//            Log.w(TAG, "Hugging Face API token is not set. Skipping embedding.")
//            return null
//        }
//
//        val client = OkHttpClient()
//        val inputStream: InputStream? = context.contentResolver.openInputStream(imageUri)
//        val bytes = inputStream?.readBytes()
//        inputStream?.close() // Ensure closed even if readBytes is null, though ?.readBytes() handles it
//
//        if (bytes == null) {
//            Log.e(TAG, "Unable to read image bytes for embedding from $imageUri")
//            return null
//        }
//
//        val mediaType = "application/octet-stream".toMediaTypeOrNull()
//        val body = RequestBody.create(mediaType, bytes)
//        val request = Request.Builder()
//            .url(HUGGING_FACE_API_URL)
//            .addHeader("Authorization", "Bearer $HUGGING_FACE_API_TOKEN")
//            .post(body)
//            .build()
//
//        try {
//            client.newCall(request).execute().use { response -> // Use 'use' block for auto-closing response
//                if (!response.isSuccessful) {
//                    Log.e(TAG, "Hugging Face API call failed: ${response.code} - ${response.message}. Body: ${response.body?.string()}")
//                    return null
//                }
//                return response.body?.string()
//            }
//        } catch (e: IOException) {
//            Log.e(TAG, "Hugging Face API call failed with IOException: ${e.message}", e)
//        }
//        return null
//    }
//}

