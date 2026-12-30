package com.valenting.ratinglist.data.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

internal class DriveHttpException(val status: Int) : IOException("Google Drive request failed ($status)")
internal data class DriveAccount(val email: String, val permissionId: String) {
    init { require(email.isNotBlank() && permissionId.isNotBlank()) }
}

/** No broad Drive scope, shared folders, updates or access outside the appData
 * namespace. Tokens are held only in memory. Never follow redirects with a token. */
internal class DriveRestFiles(private val token: String, private val prefix: String) : CloudReservedFiles {
    companion object {
        private const val BASE = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
        private const val FILE_FIELDS = "id,name,size,sha256Checksum,appProperties,createdTime"
        private const val MAX_RESPONSE = 8L * 1024 * 1024
        private const val MAX_FILES = 200_000
        private fun query(value: String) = URLEncoder.encode(value, "UTF-8")
    }
    private suspend fun <T> request(url: String, method: String = "GET", block: suspend (HttpURLConnection) -> T): T =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val address = URI(url).toURL()
            require(address.protocol == "https" && address.host == "www.googleapis.com" && address.port in listOf(-1, 443) && address.userInfo == null)
            val connection = address.openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Accept-Encoding", "identity")
                block(connection).also { currentCoroutineContext().ensureActive() }
            } finally { connection.disconnect() }
        }
    private fun HttpURLConnection.checked() {
        val status = responseCode
        if (status !in 200..299) throw DriveHttpException(status)
    }
    private fun HttpURLConnection.json(): JSONObject {
        checked()
        return inputStream.use { JSONObject(String(it.readBounded(MAX_RESPONSE), Charsets.UTF_8)) }
    }
    private fun parse(json: JSONObject): CloudFile {
        val properties = json.optJSONObject("appProperties")
        return CloudFile(json.getString("id"), json.getString("name"), json.optString("size").toLongOrNull() ?: -1L,
            json.optString("sha256Checksum").takeIf { it.isNotBlank() },
            properties?.keys()?.asSequence()?.associateWith { properties.getString(it) }.orEmpty(),
            json.optString("createdTime").takeIf { it.isNotBlank() }?.let { java.time.Instant.parse(it).toEpochMilli() })
    }
    suspend fun account(): DriveAccount = request("$BASE/about?fields=${query("user(emailAddress,permissionId)")}") {
        val user = it.json().getJSONObject("user")
        DriveAccount(user.getString("emailAddress"), user.getString("permissionId"))
    }
    /** Use the authenticated service response clock, never a device clock, for leases.
     * A missing or malformed Date header cannot authorize expiry. */
    suspend fun serverTimeMillis(): Long = request("$BASE/about?fields=${query("user(permissionId)")}") { connection ->
        connection.setRequestProperty("Cache-Control", "no-cache")
        connection.checked()
        java.time.ZonedDateTime.parse(requireNotNull(connection.getHeaderField("Date")),
            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }
    override suspend fun list(): List<CloudFile> = listMatchingPrefixes(setOf(prefix))

    /** One paginated inventory for the three private synchronization prefixes.
     * Exact client-side prefix filtering and the original completeness guards
     * remain in force; this is not a cache or a transactional Drive listing. */
    suspend fun listMatchingPrefixes(prefixes: Set<String>): List<CloudFile> {
        require(prefixes.isNotEmpty() && prefixes.all { it.matches(Regex("[a-z0-9-]+")) })
        val found = mutableListOf<CloudFile>()
        val seen = mutableSetOf<String>()
        var page: String? = null
        do {
            val queryText = "trashed = false and (" + prefixes.sorted().joinToString(" or ") { "name contains '$it'" } + ")"
            val url = "$BASE/files?spaces=appDataFolder&pageSize=1000&q=${query(queryText)}" +
                "&fields=${query("nextPageToken,incompleteSearch,files($FILE_FIELDS)")}" +
                (page?.let { "&pageToken=${query(it)}" } ?: "")
            val json = request(url) { it.json() }
            check(!json.optBoolean("incompleteSearch", false)) { "Incomplete Drive history" }
            val entries = json.getJSONArray("files")
            for (index in 0 until entries.length()) {
                val entry = entries.getJSONObject(index)
                if (prefixes.any { entry.getString("name").startsWith(it) }) found += parse(entry)
                require(found.size <= MAX_FILES)
            }
            page = json.optString("nextPageToken").takeIf { it.isNotBlank() }
            if (page != null) check(seen.add(page)) { "Repeated Drive page" }
        } while (page != null)
        require(found.map { it.id }.distinct().size == found.size) { "Inconsistent Drive listing" }
        return found
    }
    override suspend fun reserveId(): String = request("$BASE/files/generateIds?count=1&space=appDataFolder&type=files") { connection ->
        val json = connection.json()
        require(json.getString("space") == "appDataFolder" && json.getString("kind") == "drive#generatedIds")
        val ids = json.getJSONArray("ids")
        require(ids.length() == 1)
        ids.getString(0).also { fileUrl(it) }
    }

    override suspend fun findReserved(id: String): CloudFile? = try {
        request("${fileUrl(id)}?fields=${query("$FILE_FIELDS,spaces,trashed")}") { connection ->
            val json = connection.json()
            val spaces = json.getJSONArray("spaces")
            require(spaces.length() == 1 && spaces.getString(0) == "appDataFolder" && !json.getBoolean("trashed"))
            parse(json).also { require(it.id == id && it.name.startsWith(prefix)) }
        }
    } catch (failure: DriveHttpException) {
        if (failure.status == 404) null else throw failure
    }

    override suspend fun createReserved(id: String, name: String, file: File, properties: Map<String, String>): CloudFile {
        fileUrl(id)
        return try {
            createWithId(id, name, file, properties).also { require(it.id == id) }
        } catch (failure: DriveHttpException) {
            if (failure.status == 409) throw CloudSlotOccupied()
            throw failure
        }
    }

    override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile =
        createWithId(null, name, file, properties)

    private suspend fun createWithId(id: String?, name: String, file: File, properties: Map<String, String>): CloudFile {
        require(name.startsWith(prefix) && file.isFile && file.length() > 0)
        val mime = if (name.endsWith(".json")) "application/json" else "application/octet-stream"
        val metadata = JSONObject().put("name", name).put("parents", org.json.JSONArray().put("appDataFolder"))
            .put("mimeType", mime).put("appProperties", JSONObject(properties)).apply {
                if (id != null) put("id", id)
            }.toString().toByteArray(Charsets.UTF_8)
        // Resumable protocol avoids holding a large multipart body in memory. Each
        // blob is bounded; on interruption WorkManager retries and reuses finished blobs.
        val session = request("$UPLOAD?uploadType=resumable&fields=${query(FILE_FIELDS)}", "POST") { connection ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.setRequestProperty("X-Upload-Content-Type", mime)
            connection.setRequestProperty("X-Upload-Content-Length", file.length().toString())
            connection.setFixedLengthStreamingMode(metadata.size)
            connection.outputStream.use { it.write(metadata) }
            connection.checked()
            requireNotNull(connection.getHeaderField("Location")) { "Missing Drive upload session" }
        }
        return request(session, "PUT") { connection ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", mime)
            connection.setFixedLengthStreamingMode(file.length())
            val coroutine = currentCoroutineContext()
            file.inputStream().use { input -> connection.outputStream.use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    coroutine.ensureActive()
                    val size = input.read(buffer); if (size < 0) break
                    output.write(buffer, 0, size)
                }
            } }
            parse(connection.json())
        }
    }
    private fun fileUrl(id: String): String {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        return "$BASE/files/$id"
    }
    override suspend fun <T> read(id: String, read: (InputStream) -> T): T = request("${fileUrl(id)}?alt=media") { connection ->
        connection.checked()
        val coroutine = currentCoroutineContext()
        connection.inputStream.use { raw ->
            read(object : InputStream() {
                override fun read(): Int { coroutine.ensureActive(); return raw.read() }
                override fun read(b: ByteArray, off: Int, len: Int): Int { coroutine.ensureActive(); return raw.read(b, off, len) }
            })
        }
    }
    override suspend fun delete(id: String) = request(fileUrl(id), "DELETE") {
        if (it.responseCode != 404) it.checked()
    }
}
