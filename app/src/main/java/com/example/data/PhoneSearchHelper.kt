package com.example.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String
)

data class FileSearchMatch(
    val name: String,
    val pathOrUri: String,
    val sizeBytes: Long,
    val isDirectory: Boolean
)

/**
 * Privacy-safe, Play-compliant helper for:
 * - Contacts search via ContactsContract (when READ_CONTACTS granted)
 * - Scoped file/folder & MediaStore Downloads search (without prohibited broad storage permissions)
 * - Direct Flashlight / Torch toggling via CameraManager
 */
object PhoneSearchHelper {

    fun searchContacts(context: Context, query: String, maxResults: Int = 8): List<ContactMatch> {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return emptyList()

        val cleanQuery = query.trim()
        val tokens = cleanQuery.lowercase().split(" ").filter { it.length >= 2 }
        val results = LinkedHashMap<String, ContactMatch>()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && results.size < maxResults) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                    if (name.isBlank() || num.isBlank()) continue
                    val matches = cleanQuery.isBlank() ||
                        name.contains(cleanQuery, ignoreCase = true) ||
                        (tokens.isNotEmpty() && tokens.all { t -> name.contains(t, ignoreCase = true) })
                    if (matches) {
                        val key = "$name::$num"
                        results[key] = ContactMatch(displayName = name, phoneNumber = num)
                    }
                }
            }
        }
        return results.values.toList()
    }

    fun searchScopedFilesAndDownloads(context: Context, query: String, maxResults: Int = 15): List<FileSearchMatch> {
        val clean = query.trim().lowercase()
        val matches = mutableListOf<FileSearchMatch>()

        // 1. Search Assistant89Code and app external/internal directories
        val roots = listOfNotNull(
            context.getExternalFilesDir("Assistant89Code"),
            context.getExternalFilesDir(null),
            context.filesDir
        )
        for (root in roots) {
            if (!root.exists()) continue
            root.walkTopDown().maxDepth(4).forEach { file ->
                if (matches.size >= maxResults) return@forEach
                if (file == root) return@forEach
                if (clean.isBlank() || file.name.lowercase().contains(clean)) {
                    matches.add(
                        FileSearchMatch(
                            name = file.name,
                            pathOrUri = file.absolutePath,
                            sizeBytes = if (file.isDirectory) 0L else file.length(),
                            isDirectory = file.isDirectory
                        )
                    )
                }
            }
        }

        // 2. Search MediaStore.Downloads on API 29+ (zero broad storage permission required)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && matches.size < maxResults) {
            val proj = arrayOf(
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.RELATIVE_PATH,
                MediaStore.Downloads.SIZE
            )
            runCatching {
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    proj,
                    null,
                    null,
                    "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                    val pathIdx = cursor.getColumnIndex(MediaStore.Downloads.RELATIVE_PATH)
                    val sizeIdx = cursor.getColumnIndex(MediaStore.Downloads.SIZE)
                    while (cursor.moveToNext() && matches.size < maxResults) {
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val rel = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty() else "Download/"
                        val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                        if (name.isNotBlank() && (clean.isBlank() || name.lowercase().contains(clean))) {
                            matches.add(
                                FileSearchMatch(
                                    name = name,
                                    pathOrUri = "$rel$name",
                                    sizeBytes = size,
                                    isDirectory = false
                                )
                            )
                        }
                    }
                }
            }
        }

        // 3. Search user-granted SAF tree URI (Play-compliant folder access without broad storage permissions)
        val safUriStr = SecureConfigRepository.getInstance(context).currentConfig.safFolderUri
        if (safUriStr.isNotBlank() && matches.size < maxResults) {
            runCatching {
                val treeUri = android.net.Uri.parse(safUriStr)
                val docId = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
                val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                val docProj = arrayOf(
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                    android.provider.DocumentsContract.Document.COLUMN_SIZE
                )
                context.contentResolver.query(childrenUri, docProj, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val idIdx = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val mimeIdx = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_SIZE)
                    while (cursor.moveToNext() && matches.size < maxResults) {
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                        val isDir = mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR
                        if (name.isNotBlank() && (clean.isBlank() || name.lowercase().contains(clean))) {
                            matches.add(
                                FileSearchMatch(
                                    name = name,
                                    pathOrUri = "SAF/$id",
                                    sizeBytes = if (isDir) 0L else size,
                                    isDirectory = isDir
                                )
                            )
                        }
                    }
                }
            }
        }

        return matches
    }

    @Volatile
    private var lastTorchState: Boolean = false

    fun toggleTorch(context: Context, desiredOn: Boolean? = null): Result<Boolean> {
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: throw IllegalStateException("Camera service unavailable")
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: throw IllegalStateException("No camera flashlight found")

            val nextState = desiredOn ?: !lastTorchState
            cm.setTorchMode(cameraId, nextState)
            lastTorchState = nextState
            nextState
        }
    }
}
