package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import io.github.chsbuffer.revancedxposed.callMethod
import io.github.chsbuffer.revancedxposed.hookMethod
import io.github.chsbuffer.revancedxposed.spotify.SpotifyHook
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal fun SpotifyHook.installLyricsCard(bridge: ExternalLyricsBridge, localLyrics: Boolean, retrofitInvocation: Method) {
    val card = runCatching { SpotifyLyricsCard(classLoader) }.getOrNull() ?: return
    val transform = ::lyricsScrollTransformFingerprint.memberOrNull
    if (transform != null) {
        if (localLyrics) runCatching { allowLocalLyricsCards(bridge, card, retrofitInvocation) }
        transform.hookMethod {
            before { param ->
                val source = param.args[0] ?: return@before
                // Gate the input before Spotify starts the section mappers and their timeouts.
                param.args[0] = bridge.flatMapSingle(source) { pair ->
                    runCatching {
                        val layout = card.layout(pair) ?: return@runCatching bridge.singleOf(pair)
                        if (layout.hasLyricsSection && layout.hasSpotifyLyrics) {
                            return@runCatching bridge.singleOf(pair)
                        }
                        val track = bridge.rememberContextTrack(layout.track) ?: return@runCatching bridge.singleOf(pair)
                        if (!localLyrics && track.id.startsWith(LOCAL_TRACK_URI_PREFIX)) {
                            return@runCatching bridge.singleOf(pair)
                        }
                        bridge.afterLookup(track) { lyrics ->
                            if (lyrics != null || layout.hasSpotifyLyrics) layout.withLyricsSection() else pair
                        }
                    }.getOrElse { bridge.singleOf(pair) }
                }
            }
        }
        return
    }

    val mapper = ::lyricsScrollMapperFingerprint.memberOrNull ?: return
    mapper.hookMethod {
        before { param ->
            val pair = param.args[0] ?: return@before
            val layout = card.layout(pair) ?: return@before
            val track = bridge.rememberContextTrack(layout.track) ?: return@before
            if (!layout.hasLyricsSection && !track.id.startsWith(LOCAL_TRACK_URI_PREFIX)) {
                param.args[0] = layout.withLyricsSection()
            }
        }
    }
}

private fun SpotifyHook.allowLocalLyricsCards(
    bridge: ExternalLyricsBridge,
    card: SpotifyLyricsCard,
    retrofitInvocation: Method
) {
    val exclusions = ::lyricsLocalScrollExclusionsFingerprint.field.apply { isAccessible = true }
    val request = ::lyricsLocalScrollRequestFingerprint.method
    val empty = card.emptyResponse()
    retrofitInvocation.hookMethod {
        before { param ->
            if (param.args[1] != request) return@before
            val uri = (param.args[2] as? Array<*>)?.firstOrNull() as? String ?: return@before
            // Serve a blank layout locally so the file's URI stays out of Scrollsita requests.
            if (uri.startsWith(LOCAL_TRACK_URI_PREFIX)) param.result = bridge.singleOf(empty)
        }
    }
    @Suppress("UNCHECKED_CAST")
    val prefixes = exclusions.get(null) as List<String>
    val local = prefixes.indexOf(LOCAL_TRACK_URI_PREFIX)
    if (local == -1) return
    val allowed = prefixes.filterNot { it == LOCAL_TRACK_URI_PREFIX }
    runCatching { exclusions.set(null, allowed) }.getOrElse {
        // Spotify also uses fixed-size lists backed by an array for these prefixes.
        (prefixes as MutableList<String>)[local] = allowed.first()
    }
}

private class SpotifyLyricsCard(loader: ClassLoader) {
    private val trackClass = loader.loadClass("com.spotify.player.model.ContextTrack")
    private val responseClass = loader.loadClass("com.spotify.scrollsita.v1.NpvScrollResponse")
    private val sectionClass = loader.loadClass("com.spotify.scrollsita.v1.Section")
    private val lyricsClass = loader.loadClass("com.spotify.scrollsita.v1.Lyrics")
    private val structure = responseClass.getDeclaredField("structure_").apply { isAccessible = true }
    private val sections = structure.type.getDeclaredField("sections_").apply { isAccessible = true }
    private val sectionType = sectionClass.getDeclaredField("sectionTypeCase_").apply { isAccessible = true }
    private val structureNumber = responseClass.fieldNumber("STRUCTURE")
    private val sectionsNumber = structure.type.fieldNumber("SECTIONS")
    private val lyricsNumber = sectionClass.fieldNumber("LYRICS")
    private val entityUriNumber = lyricsClass.fieldNumber("ENTITY_URI")
    private val toByteArray = responseClass.getMethod("toByteArray")
    private val proto = SpotifyProto(responseClass)

    fun emptyResponse(): Any = proto.parse(ProtoMessage())

    fun layout(pair: Any): Layout? {
        val fields = pair.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        if (fields.size != 2 || fields.any { it.type != Any::class.java }) return null
        val values = fields.map { it.apply { isAccessible = true }.get(pair) }
        val track = values.singleOrNull(trackClass::isInstance) ?: return null
        val response = values.singleOrNull(responseClass::isInstance) ?: return null
        val existingSections = structure.get(response)?.let { sections.get(it) as? List<*> }.orEmpty()
        val hasLyricsSection = existingSections.any {
            sectionClass.isInstance(it) && sectionType.getInt(it) == lyricsNumber
        }
        val metadata = track.callMethod("metadata") as? Map<*, *>
        val hasSpotifyLyrics = (metadata?.get("has_lyrics") as? String).toBoolean()
        return Layout(pair, track, response, hasLyricsSection, hasSpotifyLyrics)
    }

    inner class Layout(
        private val pair: Any,
        val track: Any,
        private val response: Any,
        val hasLyricsSection: Boolean,
        val hasSpotifyLyrics: Boolean
    ) {
        fun withLyricsSection(): Any {
            if (hasLyricsSection) return pair
            return runCatching {
                val uri = track.callMethod("uri") as? String ?: return pair
                val payload = ProtoMessage().apply {
                    message(structureNumber, ProtoMessage().apply {
                        message(sectionsNumber, ProtoMessage().apply {
                            message(lyricsNumber, ProtoMessage().apply { text(entityUriNumber, uri) })
                        })
                    })
                    // Protobuf merges the two structure fields and puts the added section first.
                    write(toByteArray.invoke(response) as ByteArray)
                }
                pair.javaClass.getDeclaredConstructor(Any::class.java, Any::class.java)
                    .apply { isAccessible = true }.newInstance(track, proto.parse(payload))
            }.getOrDefault(pair)
        }
    }
}
