package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import io.github.chsbuffer.revancedxposed.findFieldDirect
import io.github.chsbuffer.revancedxposed.findMethodDirect
import io.github.chsbuffer.revancedxposed.findMethodListDirect
import java.lang.reflect.Modifier

private const val SINGLE = "io.reactivex.rxjava3.core.Single"

internal val lyricsRetrofitInvocationFingerprint = findMethodDirect {
    val retrofitFactory = findMethod {
        matcher {
            usingEqStrings("API declarations must be interfaces.")
            paramTypes("java.lang.Class")
            returnType("java.lang.Object")
        }
    }.single()
    val handler = retrofitFactory.invokes.asSequence()
        .filter { it.name == "<init>" }
        .mapNotNull { it.declaredClass }
        .distinctBy { it.name }
        .single { type -> type.interfaces.any { it.name == "java.lang.reflect.InvocationHandler" } }
    handler.methods.single { it.name == "invoke" }
}

internal val lyricsServiceMethodsFingerprint = findMethodListDirect {
    listOf("color-lyrics/v2/track/{trackId}", "color-lyrics/v3/track/{trackId}").flatMap { route ->
        findMethod {
            matcher {
                returnType(SINGLE)
                addAnnotation { addElement { stringValue(route) } }
            }
        }
    }
}

internal val lyricsLocalRequestMethodsFingerprint = findMethodListDirect {
    lyricsServiceMethodsFingerprint(this).flatMap { endpoint ->
        endpoint.callers.asSequence()
            .mapNotNull { it.declaredClass }
            .flatMap { it.methods.asSequence() }
            .filter { it.name == "<init>" }
            .flatMap { it.callers.asSequence() }
            .filter { method ->
                method.returnTypeName == SINGLE &&
                    method.paramTypeNames == listOf("java.lang.String", "java.lang.String") &&
                    method.declaredClass?.fields?.any { it.typeName == endpoint.className } == true
            }
            .distinctBy { it.descriptor }
            .toList()
    }
}

internal val lyricsResponseConvertersFingerprint = findMethodListDirect {
    listOf(LYRICS_V2, LYRICS_V3).mapNotNull { response ->
        findMethod { matcher { paramTypes(response) } }.singleOrNull { method ->
            Modifier.isStatic(method.modifiers) && method.invokes.any { it.className == response }
        }
    }
}

internal val lyricsScrollMapperFingerprint = findMethodDirect {
    findMethod {
        matcher {
            usingEqStrings("Scroll section mapper threw for ")
            paramTypes("java.lang.Object")
            returnType("java.lang.Object")
        }
    }.single()
}

internal val lyricsScrollTransformFingerprint = findMethodDirect {
    val mapper = lyricsScrollMapperFingerprint(this)
    checkNotNull(mapper.declaredClass).methods.asSequence()
        .filter { it.name == "<init>" }
        .flatMap { it.callers.asSequence() }
        .distinctBy { it.descriptor }
        .single { method ->
            method.returnTypeName == SINGLE && method.paramTypeNames == listOf(SINGLE) &&
                method.invokes.any { it.className == SINGLE && it.name == "flatMap" }
        }
}

internal val lyricsScrollInputFingerprint = findMethodDirect {
    findMethod {
        matcher {
            usingEqStrings("android-nowplaying-scroll-container")
            paramTypes("java.lang.Object")
            returnType("java.lang.Object")
        }
    }.single()
}

internal val lyricsLocalScrollTrackFingerprint = findFieldDirect {
    val input = lyricsScrollInputFingerprint(this)
    input.usingFields.map { it.field }.distinctBy { it.descriptor }.single { field ->
        field.typeName == "com.spotify.player.model.ContextTrack" && !Modifier.isStatic(field.modifiers)
    }
}

internal val lyricsLocalScrollResultFingerprint = findMethodDirect {
    // The scroll input's empty result constructor identifies the Mobius event carrying the cards.
    val emptyResult = lyricsScrollInputFingerprint(this).invokes.distinctBy { it.descriptor }.single {
        it.isConstructor && it.paramTypeNames == listOf("com.spotify.player.model.ContextTrack", "java.util.List")
    }
    checkNotNull(emptyResult.declaredClass).methods.single {
        it.isConstructor && it.paramTypeNames.size == 5 &&
            it.paramTypeNames.take(4) == listOf("com.spotify.player.model.ContextTrack", "java.lang.String", "java.util.List", "java.util.List")
    }
}

internal val lyricsLocalCardModelFingerprint = findMethodDirect {
    val lyricsModel = lyricsResponseConvertersFingerprint(this).map { it.returnTypeName }.distinct().single()
    val metadataFields = listOf(lyricsModel) + List(5) { "java.lang.String" }
    findMethod { matcher { name("<init>"); paramTypes(metadataFields) } }.single { constructor ->
        constructor.callers.any { caller -> "title" in caller.usingStrings && "image_url" in caller.usingStrings }
    }
}

internal val lyricsLocalCardItemFingerprint = findMethodDirect {
    val card = lyricsLocalCardModelFingerprint(this)
    val provider = trackLyricsAvailabilityFingerprint(this).callers.single {
        it.returnTypeName == "io.reactivex.rxjava3.core.Maybe" &&
            it.paramTypeNames == listOf("com.spotify.player.model.ContextTrack", "java.lang.String")
    }
    provider.usingFields.asSequence().map { it.field }.filter { Modifier.isStatic(it.modifiers) }
        .flatMap { getClassData(it.typeName)?.methods?.asSequence() ?: emptySequence() }
        .filter { it.name == "apply" }
        .flatMap { it.invokes.asSequence() }
        .distinctBy { it.descriptor }
        .single { it.isConstructor && it.paramTypeNames == listOf(card.className) }
}

val trackLyricsAvailabilityFingerprint = findMethodDirect {
    findMethod {
        matcher {
            usingEqStrings("has_lyrics")
            paramTypes("com.spotify.player.model.ContextTrack")
            returnType("boolean")
        }
    }.single()
}
