package com.example.wallpaperchanger

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.semantics.text
import androidx.documentfile.provider.DocumentFile
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlin.io.path.name

class MainActivity : AppCompatActivity() {

    companion object {
        const val KEY_INTERVAL_VALUE = "interval_value"
        const val KEY_INTERVAL_UNIT = "interval_unit"
        const val KEY_FOLDER_URI = "folder_uri"
        const val KEY_HUGGING_FACE_TOKEN = "hugging_face_token" // <-- NEW KEY
        val INTERVAL_UNITS = listOf("Seconds", "Minutes", "Hours", "Days")
        const val UNIQUE_WORK_NAME = "periodic_wallpaper_changer"
    }

    private lateinit var intervalValueEditText: EditText
    private lateinit var intervalUnitSpinner: AutoCompleteTextView
    private lateinit var selectFolderButton: Button
    private lateinit var selectedFolderTextView: TextView
    private lateinit var huggingFaceApiTokenEditText: EditText // <-- NEW EditText
    private lateinit var saveSettingsButton: Button

    private val prefs by lazy { getSharedPreferences("wallpaper_prefs", Context.MODE_PRIVATE) }

    private val folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let {
            try {
                val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
                contentResolver.takePersistableUriPermission(it, takeFlags)
                selectedFolderTextView.text = "Folder: ${getFileNameFromUri(it) ?: it.toString()}"
                prefs.edit().putString(KEY_FOLDER_URI, it.toString()).apply()
                Log.d("MainActivity", "Folder URI persisted: $it")
                scheduleWallpaperChangeWork()
            } catch (e: SecurityException) {
                Log.e("MainActivity", "Failed to take persistable URI permission for $it", e)
                selectedFolderTextView.text = "Error selecting folder. Please try again."
                Toast.makeText(this, "Error: Could not get permission for the folder.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Log.e("MainActivity", "Error processing folder selection for $it", e)
                selectedFolderTextView.text = "Error selecting folder."
                Toast.makeText(this, "An unexpected error occurred with folder selection.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun getFileNameFromUri(uri: Uri): String? {
        return DocumentFile.fromTreeUri(this, uri)?.name
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        intervalValueEditText = findViewById(R.id.intervalValueEditText)
        intervalUnitSpinner = findViewById(R.id.intervalUnitSpinner)
        selectFolderButton = findViewById(R.id.selectFolderButton)
        selectedFolderTextView = findViewById(R.id.selectedFolderTextView)
        huggingFaceApiTokenEditText = findViewById(R.id.huggingFaceApiTokenEditText) // <-- Initialize
        saveSettingsButton = findViewById(R.id.saveSettingsButton)

        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, INTERVAL_UNITS)
        intervalUnitSpinner.setAdapter(adapter)

        loadPreferences()

        selectFolderButton.setOnClickListener {
            folderPickerLauncher.launch(null)
        }

        saveSettingsButton.setOnClickListener {
            savePreferencesAndScheduleWork()
        }
    }

    private fun loadPreferences() {
        val intervalValue = prefs.getString(KEY_INTERVAL_VALUE, "15") ?: "15"
        val intervalUnit = prefs.getString(KEY_INTERVAL_UNIT, INTERVAL_UNITS[1]) ?: INTERVAL_UNITS[1]
        val folderUriString = prefs.getString(KEY_FOLDER_URI, null)
        val apiToken = prefs.getString(KEY_HUGGING_FACE_TOKEN, null) // <-- Load token

        intervalValueEditText.setText(intervalValue)
        intervalUnitSpinner.setText(intervalUnit, false)
        apiToken?.let { huggingFaceApiTokenEditText.setText(it) } // <-- Set token to EditText

        if (!folderUriString.isNullOrEmpty()) {
            try {
                val folderUri = Uri.parse(folderUriString)
                val persistedPerms = contentResolver.persistedUriPermissions
                val hasPermission = persistedPerms.any { it.uri == folderUri && it.isReadPermission }
                if (hasPermission) {
                    selectedFolderTextView.text = "Folder: ${getFileNameFromUri(folderUri) ?: folderUriString}"
                } else {
                    selectedFolderTextView.text = "Folder permission lost. Please re-select."
                    prefs.edit().remove(KEY_FOLDER_URI).apply()
                    Log.w("MainActivity", "Persisted URI permission lost for $folderUriString")
                }
            } catch (e: Exception) {
                Log.e("MainActivity", "Error parsing or checking folder URI: $folderUriString", e)
                selectedFolderTextView.text = "Error with saved folder. Please re-select."
                prefs.edit().remove(KEY_FOLDER_URI).apply()
            }
        } else {
            selectedFolderTextView.text = "No folder selected"
        }
    }

    private fun savePreferencesAndScheduleWork() {
        val intervalValueText = intervalValueEditText.text.toString()
        val intervalUnit = intervalUnitSpinner.text.toString()
        val apiToken = huggingFaceApiTokenEditText.text.toString().trim() // <-- Get token

        if (intervalValueText.isBlank()) {
            Toast.makeText(this, "Please enter an interval value.", Toast.LENGTH_SHORT).show()
            return
        }
        val intervalLong = intervalValueText.toLongOrNull()
        if (intervalLong == null || intervalLong <= 0) {
            Toast.makeText(this, "Please enter a valid positive interval value.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!INTERVAL_UNITS.contains(intervalUnit)) {
            Toast.makeText(this, "Please select a valid interval unit.", Toast.LENGTH_SHORT).show()
            return
        }

        prefs.edit()
            .putString(KEY_INTERVAL_VALUE, intervalValueText)
            .putString(KEY_INTERVAL_UNIT, intervalUnit)
            .putString(KEY_HUGGING_FACE_TOKEN, apiToken.ifBlank { null }) // Store token, or null if blank
            .apply()
        Log.d("MainActivity", "Preferences saved: Value=$intervalValueText, Unit=$intervalUnit, Token Blank: ${apiToken.isBlank()}")

        scheduleWallpaperChangeWork()
    }

    private fun scheduleWallpaperChangeWork() {
        val folderUriString = prefs.getString(KEY_FOLDER_URI, null)
        val apiToken = prefs.getString(KEY_HUGGING_FACE_TOKEN, null) // <-- Get token for worker

        if (folderUriString.isNullOrEmpty()) {
            Log.w("MainActivity", "Folder URI not set. Wallpaper changer will not run.")
            WorkManager.getInstance(this).cancelUniqueWork(UNIQUE_WORK_NAME)
            Toast.makeText(this, "Please select a folder first.", Toast.LENGTH_SHORT).show()
            return
        }

        val intervalValue = prefs.getString(KEY_INTERVAL_VALUE, "15")!!.toLong()
        val intervalUnit = prefs.getString(KEY_INTERVAL_UNIT, INTERVAL_UNITS[1])!!

        var repeatIntervalMillis = when (intervalUnit) {
            "Seconds" -> TimeUnit.SECONDS.toMillis(intervalValue)
            "Minutes" -> TimeUnit.MINUTES.toMillis(intervalValue)
            "Hours" -> TimeUnit.HOURS.toMillis(intervalValue)
            "Days" -> TimeUnit.DAYS.toMillis(intervalValue)
            else -> TimeUnit.MINUTES.toMillis(15)
        }

        if (repeatIntervalMillis < PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS) {
            Log.w("MainActivity", "Interval $intervalValue $intervalUnit ($repeatIntervalMillis ms) is too short. Will be set to WorkManager minimum (${PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS} ms).")
        }

        // --- Prepare WorkData to pass to the worker ---
        val workDataBuilder = Data.Builder()
            .putString(KEY_FOLDER_URI, folderUriString)

        // Only add the token to workData if it's not null or blank
        if (!apiToken.isNullOrBlank()) {
            workDataBuilder.putString(KEY_HUGGING_FACE_TOKEN, apiToken)
            Log.d("MainActivity", "Scheduling work WITH API token.")
        } else {
            Log.d("MainActivity", "Scheduling work WITHOUT API token (token is blank/null).")
        }
        val workData = workDataBuilder.build()
        // --- End WorkData preparation ---

        val wallpaperWorkRequest = PeriodicWorkRequestBuilder<WallpaperChangeWorker>(
            repeatIntervalMillis, TimeUnit.MILLISECONDS
        )
            .setInputData(workData) // <-- SET INPUT DATA HERE
            .setBackoffCriteria(
                BackoffPolicy.LINEAR,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            wallpaperWorkRequest
        )

        Log.i("MainActivity", "WorkManager task '$UNIQUE_WORK_NAME' scheduled/updated. Approx. every $intervalValue $intervalUnit. Folder: $folderUriString. Token Provided: ${!apiToken.isNullOrBlank()}")
        Toast.makeText(this, "Wallpaper changer scheduled!", Toast.LENGTH_SHORT).show()
    }
}



//package com.example.wallpaperchanger
//
//import android.content.Context
//import android.content.Intent
//import android.net.Uri
//import android.os.Bundle
//import android.util.Log
//import android.widget.ArrayAdapter
//import android.widget.AutoCompleteTextView
//import android.widget.Button
//import android.widget.EditText
//import android.widget.TextView
//import android.widget.Toast // <<--- IMPORT TOAST
//import androidx.activity.result.contract.ActivityResultContracts
//import androidx.appcompat.app.AppCompatActivity
//import androidx.compose.ui.semantics.text
//import androidx.documentfile.provider.DocumentFile // <<--- IMPORT DOCUMENTFILE
//import androidx.work.*
//import java.util.concurrent.TimeUnit
//import kotlin.io.path.name
//
//
//class MainActivity : AppCompatActivity() {
//
//    companion object {
//        const val KEY_INTERVAL_VALUE = "interval_value"
//        const val KEY_INTERVAL_UNIT = "interval_unit"
//        const val KEY_FOLDER_URI = "folder_uri"
//        val INTERVAL_UNITS = listOf("Seconds", "Minutes", "Hours", "Days")
//        const val UNIQUE_WORK_NAME = "periodic_wallpaper_changer"
//    }
//
//    private lateinit var intervalValueEditText: EditText
//    private lateinit var intervalUnitSpinner: AutoCompleteTextView
//    private lateinit var selectFolderButton: Button
//    private lateinit var selectedFolderTextView: TextView
//    private lateinit var saveSettingsButton: Button // <<--- DECLARED
//
//    private val prefs by lazy { getSharedPreferences("wallpaper_prefs", Context.MODE_PRIVATE) }
//
//    private val folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
//        uri?.let {
//            try {
//                val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
//                contentResolver.takePersistableUriPermission(it, takeFlags)
//
//                selectedFolderTextView.text = "Folder: ${getFileNameFromUri(it) ?: it.toString()}" // User-friendly name
//                prefs.edit().putString(KEY_FOLDER_URI, it.toString()).apply()
//                Log.d("MainActivity", "Folder URI persisted: $it")
//                // Schedule/update immediately after folder selection for responsiveness.
//                // The main save button will then handle interval changes.
//                scheduleWallpaperChangeWork()
//            } catch (e: SecurityException) {
//                Log.e("MainActivity", "Failed to take persistable URI permission for $it", e)
//                selectedFolderTextView.text = "Error selecting folder. Please try again."
//                Toast.makeText(this, "Error: Could not get permission for the folder.", Toast.LENGTH_LONG).show()
//            } catch (e: Exception) {
//                Log.e("MainActivity", "Error processing folder selection for $it", e)
//                selectedFolderTextView.text = "Error selecting folder."
//                Toast.makeText(this, "An unexpected error occurred with folder selection.", Toast.LENGTH_LONG).show()
//            }
//        }
//    }
//
//    // Helper to try and get a displayable name from the folder URI
//    private fun getFileNameFromUri(uri: Uri): String? {
//        return DocumentFile.fromTreeUri(this, uri)?.name
//    }
//
//    override fun onCreate(savedInstanceState: Bundle?) {
//        super.onCreate(savedInstanceState)
//        setContentView(R.layout.activity_main) // Your activity_main.xml
//
//        intervalValueEditText = findViewById(R.id.intervalValueEditText)
//        intervalUnitSpinner = findViewById(R.id.intervalUnitSpinner)
//        selectFolderButton = findViewById(R.id.selectFolderButton)
//        selectedFolderTextView = findViewById(R.id.selectedFolderTextView)
//        saveSettingsButton = findViewById(R.id.saveSettingsButton) // <<--- INITIALIZED
//
//        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, INTERVAL_UNITS)
//        intervalUnitSpinner.setAdapter(adapter)
//
//        loadPreferences()
//
//        selectFolderButton.setOnClickListener {
//            folderPickerLauncher.launch(null)
//        }
//
//        saveSettingsButton.setOnClickListener {
//            savePreferencesAndScheduleWork()
//            // Toast moved to savePreferencesAndScheduleWork upon successful scheduling
//        }
//    }
//
//    private fun loadPreferences() {
//        val intervalValue = prefs.getString(KEY_INTERVAL_VALUE, "15") ?: "15"
//        val intervalUnit = prefs.getString(KEY_INTERVAL_UNIT, INTERVAL_UNITS[1]) ?: INTERVAL_UNITS[1] // Default to "Minutes"
//        val folderUriString = prefs.getString(KEY_FOLDER_URI, null)
//
//        intervalValueEditText.setText(intervalValue)
//        intervalUnitSpinner.setText(intervalUnit, false) // 'false' to prevent filtering
//
//        if (!folderUriString.isNullOrEmpty()) {
//            try {
//                val folderUri = Uri.parse(folderUriString)
//                val persistedPerms = contentResolver.persistedUriPermissions
//                val hasPermission = persistedPerms.any { it.uri == folderUri && it.isReadPermission }
//
//                if (hasPermission) {
//                    selectedFolderTextView.text = "Folder: ${getFileNameFromUri(folderUri) ?: folderUriString}"
//                } else {
//                    selectedFolderTextView.text = "Folder permission lost. Please re-select."
//                    prefs.edit().remove(KEY_FOLDER_URI).apply()
//                    Log.w("MainActivity", "Persisted URI permission lost for $folderUriString")
//                }
//            } catch (e: Exception) {
//                Log.e("MainActivity", "Error parsing or checking folder URI: $folderUriString", e)
//                selectedFolderTextView.text = "Error with saved folder. Please re-select."
//                prefs.edit().remove(KEY_FOLDER_URI).apply()
//            }
//        } else {
//            selectedFolderTextView.text = "No folder selected"
//        }
//    }
//
//    /* // Decided to keep explicit save via button, onPause can be too aggressive
//    override fun onPause() {
//        super.onPause()
//        // savePreferencesAndScheduleWork()
//    }
//    */
//
//    private fun savePreferencesAndScheduleWork() {
//        val intervalValueText = intervalValueEditText.text.toString()
//        val intervalUnit = intervalUnitSpinner.text.toString()
//
//        if (intervalValueText.isBlank()) {
//            Log.w("MainActivity", "Interval value is blank.")
//            Toast.makeText(this, "Please enter an interval value.", Toast.LENGTH_SHORT).show()
//            return
//        }
//
//        val intervalLong = intervalValueText.toLongOrNull()
//        if (intervalLong == null || intervalLong <= 0) {
//            Log.w("MainActivity", "Invalid interval value: $intervalValueText")
//            Toast.makeText(this, "Please enter a valid positive interval value.", Toast.LENGTH_SHORT).show()
//            return
//        }
//
//        if (!INTERVAL_UNITS.contains(intervalUnit)) {
//            Log.w("MainActivity", "Invalid interval unit selected: $intervalUnit")
//            Toast.makeText(this, "Please select a valid interval unit.", Toast.LENGTH_SHORT).show()
//            return
//        }
//
//        prefs.edit()
//            .putString(KEY_INTERVAL_VALUE, intervalValueText)
//            .putString(KEY_INTERVAL_UNIT, intervalUnit)
//            .apply()
//        Log.d("MainActivity", "Preferences saved: Value=$intervalValueText, Unit=$intervalUnit")
//
//        scheduleWallpaperChangeWork() // This will now show its own Toast on success
//    }
//
//    private fun scheduleWallpaperChangeWork() {
//        val folderUriString = prefs.getString(KEY_FOLDER_URI, null)
//        if (folderUriString.isNullOrEmpty()) {
//            Log.w("MainActivity", "Folder URI not set. Wallpaper changer will not run.")
//            WorkManager.getInstance(this).cancelUniqueWork(UNIQUE_WORK_NAME)
//            Toast.makeText(this, "Please select a folder first.", Toast.LENGTH_SHORT).show()
//            return
//        }
//
//        val intervalValue = prefs.getString(KEY_INTERVAL_VALUE, "15")!!.toLong() // Already validated
//        val intervalUnit = prefs.getString(KEY_INTERVAL_UNIT, INTERVAL_UNITS[1])!! // Already validated
//
//        var repeatIntervalMillis = when (intervalUnit) {
//            "Seconds" -> TimeUnit.SECONDS.toMillis(intervalValue)
//            "Minutes" -> TimeUnit.MINUTES.toMillis(intervalValue)
//            "Hours" -> TimeUnit.HOURS.toMillis(intervalValue)
//            "Days" -> TimeUnit.DAYS.toMillis(intervalValue)
//            else -> TimeUnit.MINUTES.toMillis(15) // Should not happen due to validation
//        }
//
//        if (repeatIntervalMillis < PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS) {
//            Log.w("MainActivity", "Interval $intervalValue $intervalUnit ($repeatIntervalMillis ms) is too short for PeriodicWorkRequest. Will be set to WorkManager minimum (${PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS} ms).")
//            // WorkManager handles capping this to its minimum for periodic work.
//        }
//
//        // <<--- PASS FOLDER URI TO WORKER --- >>
////        val workData = Data.Builder()
////            .putString(KEY_FOLDER_URI, folderUriString)
////            .build()
//
//        val wallpaperWorkRequest = PeriodicWorkRequestBuilder<WallpaperChangeWorker>(
//            repeatIntervalMillis, TimeUnit.MILLISECONDS
//        )
//            //.setInputData(workData) // <<--- SET INPUT DATA
//            .setBackoffCriteria( // Optional: Define retry policy
//                BackoffPolicy.LINEAR,
//                WorkRequest.MIN_BACKOFF_MILLIS,
//                TimeUnit.MILLISECONDS)
//            .build()
//
//        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
//            UNIQUE_WORK_NAME,
//            ExistingPeriodicWorkPolicy.UPDATE, // Use UPDATE to apply new settings
//            wallpaperWorkRequest
//        )
//
//        Log.i("MainActivity", "WorkManager task '$UNIQUE_WORK_NAME' scheduled/updated. Approx. every $intervalValue $intervalUnit. Folder: $folderUriString")
//        Toast.makeText(this, "Wallpaper changer scheduled!", Toast.LENGTH_SHORT).show()
//    }
//}
