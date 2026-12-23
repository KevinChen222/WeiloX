package com.amplayer.navidrome.core.automation.mcp

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

internal data class McpHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray,
)

internal data class McpHttpResponse(
    val statusCode: Int,
    val reasonPhrase: String,
    val body: ByteArray = ByteArray(0),
    val contentType: String? = CONTENT_TYPE_JSON,
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    companion object {
        const val CONTENT_TYPE_JSON: String = "application/json; charset=utf-8"
    }
}

internal sealed interface McpHttpParseResult {
    data object EmptyEof : McpHttpParseResult
    data class Parsed(val request: McpHttpRequest) : McpHttpParseResult
    data class Rejected(val response: McpHttpResponse) : McpHttpParseResult
}

/**
 * Hardened minimal HTTP/1.1 request reader and response writer for the loopback MCP adapter.
 * Enforces strict header/body ceilings, POST-only `/mcp` routing, loopback-only `Host` checks
 * (DNS rebinding defense), non-empty `Origin` rejection (CSRF defense), and constant-time
 * Bearer authentication without logging secrets.
 */
internal object LoopbackMcpHttpParser {
    const val SOCKET_READ_TIMEOUT_MS: Int = 5_000
    const val MAX_HEADER_BYTES: Int = 8_192
    const val MAX_BODY_BYTES: Int = 262_144
    const val MCP_ENDPOINT_PATH: String = "/mcp"

    private const val MAX_CHUNK_LINE_BYTES: Int = 128
    private const val BEARER_PREFIX: String = "Bearer "
    private val IPV4_LOOPBACK_HOST: String = listOf(127, 0, 0, 1).joinToString(".")
    private val SINGLE_VALUE_HEADERS: Set<String> = setOf(
        "host",
        "content-length",
        "authorization",
        "transfer-encoding",
    )

    fun readRequest(input: InputStream): McpHttpParseResult {
        val headerBlock = readHeaderBlock(input)
        return when (headerBlock) {
            is HeaderReadResult.EmptyEof -> McpHttpParseResult.EmptyEof
            is HeaderReadResult.TooLarge -> McpHttpParseResult.Rejected(
                jsonErrorResponse(
                    statusCode = 431,
                    reasonPhrase = "Request Header Fields Too Large",
                    errorCode = "headers_too_large",
                    message = "HTTP headers exceed $MAX_HEADER_BYTES byte limit",
                ),
            )
            is HeaderReadResult.Incomplete -> McpHttpParseResult.Rejected(
                jsonErrorResponse(
                    statusCode = 400,
                    reasonPhrase = "Bad Request",
                    errorCode = "malformed_http",
                    message = "Incomplete HTTP request headers",
                ),
            )
            is HeaderReadResult.Complete -> parseRequestAfterHeaders(headerBlock.text, input)
        }
    }

    fun validateBearerAuth(
        headers: Map<String, String>,
        verifyToken: (String?) -> Boolean,
    ): McpHttpResponse? {
        val rawAuth = headers["authorization"]?.trim()
        val token = extractBearerToken(rawAuth)
        if (token == null || !verifyToken(token)) {
            return jsonErrorResponse(
                statusCode = 401,
                reasonPhrase = "Unauthorized",
                errorCode = "unauthorized",
                message = "Missing or invalid MCP bearer token",
                extraHeaders = mapOf("WWW-Authenticate" to "Bearer"),
            )
        }
        return null
    }

    fun isAllowedLoopbackHost(rawHost: String?): Boolean {
        val normalized = rawHost?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return false
        if (normalized.any { it.isWhitespace() || it == '/' || it == '@' || it == '\\' }) return false
        if (normalized.startsWith("[")) {
            val closeIdx = normalized.indexOf(']')
            if (closeIdx <= 1) return false
            val ipv6Literal = normalized.substring(0, closeIdx + 1)
            if (ipv6Literal != "[::1]") return false
            val remainder = normalized.substring(closeIdx + 1)
            if (remainder.isEmpty()) return true
            if (!remainder.startsWith(":")) return false
            return isValidPort(remainder.substring(1))
        }
        val colonIdx = normalized.indexOf(':')
        val hostPart: String
        if (colonIdx < 0) {
            hostPart = normalized
        } else {
            if (normalized.indexOf(':', colonIdx + 1) >= 0) return false
            hostPart = normalized.substring(0, colonIdx)
            if (!isValidPort(normalized.substring(colonIdx + 1))) return false
        }
        return hostPart == "localhost" || hostPart == IPV4_LOOPBACK_HOST
    }

    fun writeResponse(output: OutputStream, response: McpHttpResponse) {
        val builder = StringBuilder(256)
        builder.append("HTTP/1.1 ").append(response.statusCode).append(' ').append(response.reasonPhrase).append("\r\n")
        builder.append("Connection: close\r\n")
        builder.append("Cache-Control: no-store\r\n")
        builder.append("X-Content-Type-Options: nosniff\r\n")
        if (response.contentType != null && response.body.isNotEmpty()) {
            builder.append("Content-Type: ").append(response.contentType).append("\r\n")
        }
        for ((name, value) in response.extraHeaders) {
            builder.append(name).append(": ").append(value).append("\r\n")
        }
        builder.append("Content-Length: ").append(response.body.size).append("\r\n")
        builder.append("\r\n")
        output.write(builder.toString().toByteArray(StandardCharsets.ISO_8859_1))
        if (response.body.isNotEmpty()) {
            output.write(response.body)
        }
        output.flush()
    }

    fun jsonErrorResponse(
        statusCode: Int,
        reasonPhrase: String,
        errorCode: String,
        message: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): McpHttpResponse {
        val escapedMsg = message.replace("\\", "\\\\").replace("\"", "\\\"")
        val body = """{"ok":false,"errorCode":"$errorCode","message":"$escapedMsg"}"""
            .toByteArray(StandardCharsets.UTF_8)
        return McpHttpResponse(
            statusCode = statusCode,
            reasonPhrase = reasonPhrase,
            body = body,
            contentType = McpHttpResponse.CONTENT_TYPE_JSON,
            extraHeaders = extraHeaders,
        )
    }

    private fun parseRequestAfterHeaders(headerText: String, input: InputStream): McpHttpParseResult {
        val lines = headerText.split("\r\n", "\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = requestLine.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) {
            return McpHttpParseResult.Rejected(
                jsonErrorResponse(400, "Bad Request", "malformed_http", "Invalid HTTP/1.1 request line"),
            )
        }
        val method = parts[0].trim()
        val path = parts[1].substringBefore('?')
        if (path != MCP_ENDPOINT_PATH) {
            return McpHttpParseResult.Rejected(
                jsonErrorResponse(404, "Not Found", "not_found", "Endpoint not found"),
            )
        }
        if (method != "POST") {
            return McpHttpParseResult.Rejected(
                jsonErrorResponse(
                    statusCode = 405,
                    reasonPhrase = "Method Not Allowed",
                    errorCode = "method_not_allowed",
                    message = "Only POST $MCP_ENDPOINT_PATH is allowed",
                    extraHeaders = mapOf("Allow" to "POST"),
                ),
            )
        }

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) continue
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) {
                return McpHttpParseResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "malformed_header", "Malformed HTTP header"),
                )
            }
            val name = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
            val value = line.substring(colonIdx + 1).trim()
            if (name.isEmpty()) {
                return McpHttpParseResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "malformed_header", "Empty HTTP header name"),
                )
            }
            if (name in SINGLE_VALUE_HEADERS && name in headers) {
                return McpHttpParseResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "duplicate_header", "Duplicate '$name' header"),
                )
            }
            if (name == "origin" && name in headers) {
                headers[name] = "${headers[name]}, $value"
            } else {
                headers[name] = value
            }
        }

        if (!isAllowedLoopbackHost(headers["host"])) {
            return McpHttpParseResult.Rejected(
                jsonErrorResponse(403, "Forbidden", "forbidden_host", "Non-loopback Host header rejected"),
            )
        }
        if (!headers["origin"].isNullOrBlank()) {
            return McpHttpParseResult.Rejected(
                jsonErrorResponse(403, "Forbidden", "forbidden_origin", "Non-empty Origin header rejected"),
            )
        }

        val bodyResult = readBoundedBody(headers, input)
        return when (bodyResult) {
            is BodyReadResult.Complete -> McpHttpParseResult.Parsed(
                McpHttpRequest(method = method, path = path, headers = headers, body = bodyResult.bytes),
            )
            is BodyReadResult.Rejected -> McpHttpParseResult.Rejected(bodyResult.response)
        }
    }

    private fun readBoundedBody(headers: Map<String, String>, input: InputStream): BodyReadResult {
        val transferEncoding = headers["transfer-encoding"]?.lowercase(Locale.ROOT)
        if (transferEncoding != null) {
            if (transferEncoding != "chunked") {
                return BodyReadResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "unsupported_transfer_encoding", "Unsupported Transfer-Encoding"),
                )
            }
            return readChunkedBody(input)
        }
        val contentLengthHeader = headers["content-length"] ?: return BodyReadResult.Complete(ByteArray(0))
        val contentLength = contentLengthHeader.toLongOrNull()
        if (contentLength == null || contentLength < 0L) {
            return BodyReadResult.Rejected(
                jsonErrorResponse(400, "Bad Request", "invalid_content_length", "Invalid Content-Length header"),
            )
        }
        if (contentLength > MAX_BODY_BYTES) {
            return BodyReadResult.Rejected(payloadTooLargeResponse())
        }
        val expected = contentLength.toInt()
        if (expected == 0) return BodyReadResult.Complete(ByteArray(0))
        val buffer = ByteArray(expected)
        var offset = 0
        while (offset < expected) {
            val read = input.read(buffer, offset, expected - offset)
            if (read < 0) {
                return BodyReadResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "truncated_body", "Unexpected EOF while reading request body"),
                )
            }
            offset += read
        }
        return BodyReadResult.Complete(buffer)
    }

    private fun readChunkedBody(input: InputStream): BodyReadResult {
        val output = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input, MAX_CHUNK_LINE_BYTES)
                ?: return BodyReadResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "malformed_chunk", "Invalid chunked framing"),
                )
            val hexPart = sizeLine.substringBefore(';').trim()
            val chunkSize = hexPart.toIntOrNull(16)
            if (chunkSize == null || chunkSize < 0) {
                return BodyReadResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "malformed_chunk", "Invalid chunk size"),
                )
            }
            if (chunkSize == 0) {
                return BodyReadResult.Complete(output.toByteArray())
            }
            if (output.size() + chunkSize > MAX_BODY_BYTES) {
                return BodyReadResult.Rejected(payloadTooLargeResponse())
            }
            val chunk = ByteArray(chunkSize)
            var offset = 0
            while (offset < chunkSize) {
                val read = input.read(chunk, offset, chunkSize - offset)
                if (read < 0) {
                    return BodyReadResult.Rejected(
                        jsonErrorResponse(400, "Bad Request", "truncated_body", "Unexpected EOF in chunked body"),
                    )
                }
                offset += read
            }
            output.write(chunk)
            // Consume mandatory CRLF terminator after each chunk payload.
            val trailing = readAsciiLine(input, 4)
            if (trailing == null || trailing.isNotEmpty()) {
                return BodyReadResult.Rejected(
                    jsonErrorResponse(400, "Bad Request", "malformed_chunk", "Missing CRLF after chunk"),
                )
            }
        }
    }

    private fun readHeaderBlock(input: InputStream): HeaderReadResult {
        val out = ByteArrayOutputStream(512)
        var state = 0
        var lastWasLf = false
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (out.size() == 0) HeaderReadResult.EmptyEof else HeaderReadResult.Incomplete
            }
            if (out.size() >= MAX_HEADER_BYTES) {
                return HeaderReadResult.TooLarge
            }
            out.write(b)
            when (b) {
                '\r'.code -> {
                    state = if (state == 0 || state == 2) state + 1 else 1
                    lastWasLf = false
                }
                '\n'.code -> {
                    if (lastWasLf) {
                        val raw = out.toByteArray()
                        val text = String(raw, 0, raw.size - 2, StandardCharsets.ISO_8859_1)
                        return HeaderReadResult.Complete(text)
                    }
                    state = if (state == 1 || state == 3) state + 1 else 0
                    if (state == 4) {
                        val raw = out.toByteArray()
                        val text = String(raw, 0, raw.size - 4, StandardCharsets.ISO_8859_1)
                        return HeaderReadResult.Complete(text)
                    }
                    lastWasLf = true
                }
                else -> {
                    state = 0
                    lastWasLf = false
                }
            }
        }
    }

    private fun readAsciiLine(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(32)
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, end, StandardCharsets.ISO_8859_1)
            }
            if (out.size() >= maxBytes) return null
            out.write(b)
        }
    }

    private fun extractBearerToken(rawAuth: String?): String? {
        if (rawAuth == null || rawAuth.length <= BEARER_PREFIX.length) return null
        if (!rawAuth.regionMatches(0, BEARER_PREFIX, 0, BEARER_PREFIX.length, ignoreCase = true)) return null
        val token = rawAuth.substring(BEARER_PREFIX.length).trim()
        if (token.isEmpty() || token.any { it.isWhitespace() }) return null
        return token
    }

    private fun isValidPort(rawPort: String): Boolean {
        if (rawPort.isEmpty() || rawPort.length > 5 || !rawPort.all { it.isDigit() }) return false
        val value = rawPort.toIntOrNull() ?: return false
        return value in 1..65_535
    }

    private fun payloadTooLargeResponse(): McpHttpResponse = jsonErrorResponse(
        statusCode = 413,
        reasonPhrase = "Payload Too Large",
        errorCode = "payload_too_large",
        message = "Request body exceeds $MAX_BODY_BYTES byte limit",
    )

    private sealed interface HeaderReadResult {
        data object EmptyEof : HeaderReadResult
        data object Incomplete : HeaderReadResult
        data object TooLarge : HeaderReadResult
        data class Complete(val text: String) : HeaderReadResult
    }

    private sealed interface BodyReadResult {
        data class Complete(val bytes: ByteArray) : BodyReadResult
        data class Rejected(val response: McpHttpResponse) : BodyReadResult
    }
}
