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

private val lyricsScrollInput = findMethodDirect {
    findMethod {
        matcher {
            usingEqStrings("android-nowplaying-scroll-container")
            paramTypes("java.lang.Object")
            returnType("java.lang.Object")
        }
    }.single()
}

internal val lyricsLocalScrollExclusionsFingerprint = findFieldDirect {
    val input = lyricsScrollInput(this)
    input.usingFields.map { it.field }.distinctBy { it.descriptor }.single { field ->
        field.typeName == "java.util.List" && Modifier.isStatic(field.modifiers) &&
            field.readers.all { it.descriptor == input.descriptor } &&
            field.declaredClass.methods.any {
                it.name == "<clinit>" && LOCAL_TRACK_URI_PREFIX in it.usingStrings
            }
    }
}

internal val lyricsLocalScrollRequestFingerprint = findMethodDirect {
    findMethod {
        matcher {
            returnType(SINGLE)
            addAnnotation { addElement { stringValue("scrollsita/v1/scroll/{now_playing_uri}") } }
        }
    }.single()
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
