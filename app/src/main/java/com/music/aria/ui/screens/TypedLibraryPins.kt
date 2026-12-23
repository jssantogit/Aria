package com.music.aria.ui.screens

import org.json.JSONArray
import org.json.JSONObject

internal const val MAX_TYPED_LIBRARY_PINS = 100

/** Shared ordered pin mechanics; callers own their distinct typed identity and validation. */
internal fun <T, K> toggleTypedLibraryPin(
    pins: List<T>,
    target: T,
    key: (T) -> K,
    valid: (T) -> Boolean,
): List<T> {
    if (!valid(target)) return pins
    val distinct = pins.distinctBy(key)
    val targetKey = key(target)
    return if (distinct.any { key(it) == targetKey }) {
        distinct.filterNot { key(it) == targetKey }
    } else if (distinct.size >= MAX_TYPED_LIBRARY_PINS) distinct else distinct + target
}

/** Encode only admitted, unique pins, leaving the original JSON schema to each adapter. */
internal fun <T, K> encodeTypedLibraryPins(
    pins: List<T>,
    key: (T) -> K,
    valid: (T) -> Boolean,
    encode: (T) -> JSONObject,
): String = JSONArray().apply {
    pins.asSequence().filter(valid).distinctBy(key)
        .take(MAX_TYPED_LIBRARY_PINS).forEach { put(encode(it)) }
}.toString()

/** Reuse the existing bounded recovery policy without mixing any persisted namespace. */
internal fun <T, K> decodeTypedLibraryPins(
    raw: String?,
    key: (T) -> K,
    valid: (T) -> Boolean,
    decode: (JSONObject) -> T?,
): List<T> {
    val array = runCatching { JSONArray(raw ?: "[]") }.getOrNull() ?: return emptyList()
    val result = ArrayList<T>()
    val seen = HashSet<K>()
    for (i in 0 until minOf(array.length(), MAX_TYPED_LIBRARY_PINS * 3)) {
        val row = array.optJSONObject(i) ?: continue
        val pin = decode(row) ?: continue
        if (valid(pin) && seen.add(key(pin))) result += pin
        if (result.size == MAX_TYPED_LIBRARY_PINS) break
    }
    return result
}
