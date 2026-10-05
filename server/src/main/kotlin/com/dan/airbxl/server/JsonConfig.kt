package com.dan.airbxl.server

import kotlinx.serialization.json.Json
import org.springframework.context.annotation.Configuration
import org.springframework.http.converter.HttpMessageConverters
import org.springframework.http.converter.json.KotlinSerializationJsonHttpMessageConverter
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * Les types @Serializable de :core (Settings, AlertState) passent par kotlinx.serialization.
 * Même configuration que les applis : valeurs par défaut écrites, clés inconnues ignorées
 * (compatibilité entre versions d'appli et de serveur).
 */
@Configuration
class JsonConfig : WebMvcConfigurer {
    override fun configureMessageConverters(builder: HttpMessageConverters.ServerBuilder) {
        builder.withKotlinSerializationJsonConverter(
            KotlinSerializationJsonHttpMessageConverter(Json { encodeDefaults = true; ignoreUnknownKeys = true })
        )
    }
}
