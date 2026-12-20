package app.daynu

import app.daynu.data.AvatarFeature
import app.daynu.data.AvatarPreset
import app.daynu.data.AvatarStyle
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class AvatarCatalogTest {
    @Test fun hairPaletteMatchesEveryLabelAndPreservesLegacyLavender() {
        assertEquals(AvatarFeature.HairColor.choices.size,hairPalette.size)
        assertEquals(listOf(0xFF292136,0xFF51322C,0xFF9C4C31,0xFFDCAA65,0xFF9A80C9,
            0xFF956548,0xFF888294,0xFFE8DFE8,0xFF485F99,0xFFD891AF),hairPalette)
    }

    @Test fun preservesClassicIndicesAndDefaultsNewLayers() {
        val old=AvatarStyle.decode("Skin=5,Hair=3,HairColor=4,Face=2,Eyes=3,Top=2,TopColor=4,Accessory=3")
        assertEquals("Melena",AvatarFeature.Hair.choices[old[AvatarFeature.Hair]])
        assertEquals("Pañuelo",AvatarFeature.Accessory.choices[old[AvatarFeature.Accessory]])
        assertEquals(5,old[AvatarFeature.Skin])
        assertEquals(0,old[AvatarFeature.Shape])
        assertEquals(0,old[AvatarFeature.Beard])
        assertEquals(old,AvatarStyle.decode(old.encode()))
        assertEquals(AvatarStyle.decode(""),AvatarStyle.decode("Skin=-1,Shape=100,Hair=999,Alien=4"))
    }

    @Test fun allPresetsCanUseEveryLayerAndRandomStylesAreSerializable() {
        assertEquals(3,AvatarPreset.entries.map { it.style()[AvatarFeature.Shape] }.toSet().size)
        for (preset in AvatarPreset.entries) for (feature in AvatarFeature.entries) {
            for (i in feature.choices.indices) assertEquals(i,preset.style().with(feature,i)[feature])
        }
        val random=Random(6)
        repeat(100) {
            val avatar=AvatarStyle.random(random)
            assertEquals(avatar,AvatarStyle.decode(avatar.encode()))
            assertTrue(AvatarFeature.entries.all { avatar[it] in it.choices.indices })
        }
    }

    @Test fun refinedMasculinePresetPreservesLegacyCustomAvatars() {
        val masculine=AvatarPreset.Masculine.style()
        assertEquals(3,masculine[AvatarFeature.Shape])
        assertEquals(2,masculine[AvatarFeature.Frame])
        assertEquals(0,masculine[AvatarFeature.Hair])
        assertEquals(3,masculine[AvatarFeature.Brows])
        assertEquals(1,masculine[AvatarFeature.Face])
        assertEquals(5,masculine[AvatarFeature.Beard])
        val previous=AvatarStyle.decode("Shape=3,Frame=2,Hair=5,Beard=1,Brows=2,Top=4,TopColor=8")
        assertEquals(5,previous[AvatarFeature.Hair])
        assertEquals(1,previous[AvatarFeature.Beard])
        assertEquals(2,previous[AvatarFeature.Brows])
        assertEquals(previous,AvatarStyle.decode(previous.encode()))
    }
}
