package app.daynu.data

import kotlin.random.Random

enum class AvatarFeature(val group: String, val label: String, vararg val choices: String) {
    Skin("Aspecto", "Piel", "Marfil", "Melocotón", "Miel", "Cobre", "Castaño", "Ébano", "Porcelana", "Oliva", "Caoba", "Nuez"),
    Shape("Aspecto", "Contorno", "Ovalado", "Redondo", "Alargado", "Cuadrado", "Angular", "Suave"),
    Frame("Aspecto", "Silueta", "Media", "Estrecha", "Ancha"),
    Hair("Pelo", "Peinado", "Onda", "Rizos", "Corto", "Melena", "Rapado", "Cepillo", "Recto", "Mechones", "Bob", "Largo liso", "Ondulado", "Afro", "Coleta", "Moño", "Pompadour", "Mullet"),
    HairColor("Pelo", "Color", "Tinta", "Castaño", "Cobre", "Arena", "Lavanda", "Avellana", "Gris", "Blanco", "Azul", "Rosa"),
    Face("Rostro", "Expresión", "En calma", "Sonrisa", "Pecas", "Relajada", "Pícara"),
    Eyes("Rostro", "Color de ojos", "Castaño", "Verde", "Azul", "Violeta", "Ámbar", "Gris"),
    EyeShape("Rostro", "Ojos", "Almendrados", "Redondos", "Estrechos", "Rasgados"),
    Brows("Rostro", "Cejas", "Suaves", "Finas", "Gruesas", "Rectas", "Arqueadas"),
    Nose("Rostro", "Nariz", "Corta", "Redonda", "Recta", "Ancha"),
    Beard("Rostro", "Barba", "Ninguna", "Corta", "Completa", "Bigote", "Perilla", "Incipiente"),
    Top("Ropa", "Prenda", "Camiseta", "Sudadera", "Chaqueta", "Capucha", "Camisa", "Jersey", "Deporte", "Sobreprenda"),
    TopColor("Ropa", "Color", "Lavanda", "Azafrán", "Verde", "Azul noche", "Coral", "Ciruela", "Hielo", "Teja", "Petróleo"),
    Accessory("Extras", "Accesorio", "Ninguno", "Gafas redondas", "Pendiente", "Pañuelo", "Gafas rectas", "Gafas de sol", "Collar", "Gorra", "Gorro"),
    Backdrop("Fondo", "Escena", "Horizonte Daynu", "Cielo lavanda", "Atardecer", "Noche", "Colinas")
}

data class AvatarStyle(private val values: Map<AvatarFeature, Int> = emptyMap()) {
    operator fun get(feature: AvatarFeature): Int = values[feature]?.takeIf { it in feature.choices.indices }
        ?: if (feature == AvatarFeature.Skin) 2 else 0

    fun with(feature: AvatarFeature, variant: Int) = AvatarStyle(values + (feature to variant))
    fun encode() = AvatarFeature.entries.joinToString(",") { "${it.name}=${this[it]}" }

    companion object {
        fun decode(encoded: String): AvatarStyle {
            val fields = encoded.split(',').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val settings = AvatarFeature.entries.associateWith { feature ->
                fields[feature.name]?.toIntOrNull()?.takeIf { it in feature.choices.indices }
                    ?: AvatarStyle()[feature]
            }
            return AvatarStyle(settings)
        }

        fun random(random: Random = Random.Default) = AvatarStyle(AvatarFeature.entries.associateWith {
            random.nextInt(it.choices.size)
        })
    }
}

enum class AvatarPreset(val label: String, private val initial: String) {
    Masculine("Masculino", "Shape=3,Frame=2,Hair=0,EyeShape=0,Brows=3,Face=1,Beard=5,Top=4,TopColor=8"),
    Feminine("Femenino", "Shape=5,Frame=1,Hair=10,EyeShape=3,Brows=4,Face=1,Top=5,TopColor=4"),
    Neutral("Neutro", "Shape=4,Hair=8,Brows=1,Top=3,TopColor=2");

    fun style() = AvatarStyle.decode(initial)
}
