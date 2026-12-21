package com.gamemodstudio.feature.modder

import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.ValueDataType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickModClassifierTest {

    @Test
    fun classifiesGodotAndRpgMakerValuesIntoFriendlyQuickModBuckets() {
        val values = listOf(
            GameValueRecord(
                id = "1",
                projectId = "p",
                category = "★ Godot Autoload",
                sourceFile = "game_state.gd",
                pathKey = "assets/singleton/game_state.gd::gd_line=2:var=money",
                displayName = "GameState.money",
                dataType = ValueDataType.INT,
                originalValue = "1000"
            ),
            GameValueRecord(
                id = "2",
                projectId = "p",
                category = "★ Tiền & Vật phẩm",
                sourceFile = "item_catalog.gd",
                pathKey = "assets/data/item_catalog.gd::gd_dict=4:key=price",
                displayName = "ItemCatalog[price] (L4)",
                dataType = ValueDataType.INT,
                originalValue = "500"
            ),
            GameValueRecord(
                id = "3",
                projectId = "p",
                category = "Godot Const",
                sourceFile = "pleasure_gauge.gd",
                pathKey = "assets/scene/common/pleasure_gauge.gd::gd_line=2:var=MAX_GAUGE",
                displayName = "PleasureGauge.MAX_GAUGE",
                dataType = ValueDataType.DOUBLE,
                originalValue = "100.0"
            ),
            GameValueRecord(
                id = "4",
                projectId = "p",
                category = "★ Event & Switch",
                sourceFile = "unlock_table.gd",
                pathKey = "assets/singleton/game/unlock_table.gd::gd_dict=8:key=unlocked",
                displayName = "UnlockTable[unlocked] (L8)",
                dataType = ValueDataType.BOOLEAN,
                originalValue = "false"
            )
        )

        val quick = QuickModClassifier.extractQuickMods(values)
        assertEquals(4, quick.size)

        val money = quick.first { it.record.id == "1" }
        assertEquals(QuickModBucket.ECONOMY, money.bucket)
        assertTrue(money.friendlyTitle.contains("Tiền tệ / Vàng"))

        val price = quick.first { it.record.id == "2" }
        assertEquals(QuickModBucket.ECONOMY, price.bucket)
        assertTrue(QuickModClassifier.isPriceLike(price.record))

        val gauge = quick.first { it.record.id == "3" }
        assertEquals(QuickModBucket.STATS, gauge.bucket)
        assertTrue(gauge.friendlyTitle.contains("Thanh đo Gauge"))

        val unlock = quick.first { it.record.id == "4" }
        assertEquals(QuickModBucket.UNLOCKS, unlock.bucket)
        assertTrue(unlock.friendlyTitle.contains("Mở khóa nội dung"))
        assertEquals(ModSafetyLevel.SAFE, unlock.safetyLevel)
        assertEquals(ModSafetyLevel.SAFE, money.safetyLevel)
        assertEquals(ModSafetyLevel.SAFE, price.safetyLevel)
        assertEquals(ModSafetyLevel.SAFE, gauge.safetyLevel)
    }

    @Test
    fun distinguishesSafeCautionAndRiskyBinaryConstants() {
        val unnamedGdc = GameValueRecord(
            id = "r1",
            projectId = "p",
            category = "Godot Bytecode",
            sourceFile = "main.gdc",
            pathKey = "assets/main.gdc::gd_bin_i32@120",
            displayName = "main.const_int#3",
            dataType = ValueDataType.INT,
            originalValue = "4"
        )
        val internalFlag = GameValueRecord(
            id = "r2",
            projectId = "p",
            category = "Godot Bytecode",
            sourceFile = "loader.gdc",
            pathKey = "assets/loader.gdc::gd_bin_bool@44",
            displayName = "Loader.is_loading",
            dataType = ValueDataType.BOOLEAN,
            originalValue = "false"
        )
        val dayProgress = GameValueRecord(
            id = "c1",
            projectId = "p",
            category = "★ Godot Autoload",
            sourceFile = "game_state.gdc",
            pathKey = "assets/singleton/game_state.gdc::gd_bin_i32@64",
            displayName = "GameState.day",
            dataType = ValueDataType.INT,
            originalValue = "1"
        )

        assertEquals(ModSafetyLevel.RISKY, QuickModClassifier.assessSafety(unnamedGdc).first)
        assertEquals(ModSafetyLevel.RISKY, QuickModClassifier.assessSafety(internalFlag).first)
        assertEquals(ModSafetyLevel.CAUTION, QuickModClassifier.assessSafety(dayProgress).first)
        // Internal engine booleans must NOT be auto-classified into QuickModBucket.UNLOCKS
        assertEquals(null, QuickModClassifier.classifySingle(internalFlag))

        // Japanese & non-standard currency names (_yen, shojikin, points) MUST be SAFE ECONOMY
        val yenVar = GameValueRecord(
            id = "jp1",
            projectId = "p",
            category = "★ Godot Autoload",
            sourceFile = "wallet.gdc",
            pathKey = "assets/singleton/wallet.gdc::gd_bin_i32@32",
            displayName = "Wallet._yen",
            dataType = ValueDataType.INT,
            originalValue = "500"
        )
        val yenQuick = QuickModClassifier.classifySingle(yenVar)!!
        assertEquals(QuickModBucket.ECONOMY, yenQuick.bucket)
        assertEquals(ModSafetyLevel.SAFE, yenQuick.safetyLevel)
        assertTrue(QuickModClassifier.isMoneyLike(yenVar))
    }

    @Test
    fun humanizesUnityScriptableObjectVariablesIntoVietnameseAndMarksSafeEffectsAndUnlocks() {
        val bathBonus = GameValueRecord(
            id = "u1",
            projectId = "p",
            category = "Unity MonoBehaviour",
            sourceFile = "data.unity3d/resources.assets",
            pathKey = "assets/bin/Data/data.unity3d::unityfs@node=resources.assets|uasset_mb@pathId=15675|off=84|type=INT|field=effectBonus",
            displayName = "BathSalt_104_BS_104 [Muối tắm Hoa Hồng] • effectBonus",
            dataType = ValueDataType.INT,
            originalValue = "100"
        )
        val unlockReq = GameValueRecord(
            id = "u2",
            projectId = "p",
            category = "Unity MonoBehaviour",
            sourceFile = "data.unity3d/resources.assets",
            pathKey = "assets/bin/Data/data.unity3d::unityfs@node=resources.assets|uasset_mb@pathId=15675|off=64|type=INT|field=unlockReq",
            displayName = "ImportantItem_902_Item_902 • unlockReq",
            dataType = ValueDataType.INT,
            originalValue = "171"
        )
        val gauge = GameValueRecord(
            id = "u3",
            projectId = "p",
            category = "Unity MonoBehaviour",
            sourceFile = "data.unity3d/resources.assets",
            pathKey = "assets/bin/Data/data.unity3d::unityfs@node=resources.assets|uasset_mb@pathId=15699|off=76|type=INT|field=gaugeThreshold",
            displayName = "OsawariLevel_01_00 • gaugeThreshold",
            dataType = ValueDataType.INT,
            originalValue = "900"
        )

        val q1 = QuickModClassifier.classifySingle(bathBonus)!!
        assertEquals(QuickModBucket.STATS, q1.bucket)
        assertEquals(ModSafetyLevel.SAFE, q1.safetyLevel)
        assertTrue(q1.friendlyTitle.contains("Muối tắm Hoa Hồng"))
        assertTrue(q1.friendlyTitle.contains("Điểm cộng hiệu ứng"))

        val q2 = QuickModClassifier.classifySingle(unlockReq)!!
        assertEquals(QuickModBucket.UNLOCKS, q2.bucket)
        assertEquals(ModSafetyLevel.SAFE, q2.safetyLevel)
        assertTrue(QuickModClassifier.isNumericUnlockReq(unlockReq))
        assertTrue(q2.friendlyTitle.contains("Vật phẩm quan trọng"))

        val q3 = QuickModClassifier.classifySingle(gauge)!!
        assertEquals(QuickModBucket.STATS, q3.bucket)
        assertEquals(ModSafetyLevel.SAFE, q3.safetyLevel)
        assertTrue(QuickModClassifier.isGaugeThresholdLike(gauge))
        assertTrue(q3.friendlyTitle.contains("Ngưỡng thanh đo"))

        // Legacy tierOrUses (could be Unity enum / Array.size in old scans) must NEVER be SAFE
        val legacyTierOrUses = GameValueRecord(
            id = "u4",
            projectId = "p",
            category = "Unity MonoBehaviour",
            sourceFile = "data.unity3d/resources.assets",
            pathKey = "assets/bin/Data/data.unity3d::unityfs@node=resources.assets|uasset_mb@pathId=15675|off=76|type=INT|field=tierOrUses",
            displayName = "BathSalt_104_BS_104 • tierOrUses",
            dataType = ValueDataType.INT,
            originalValue = "2"
        )
        assertTrue(
            "tierOrUses must NOT be marked SAFE so x5 preset can never corrupt serialized arrays/enums",
            QuickModClassifier.assessSafety(legacyTierOrUses).first != ModSafetyLevel.SAFE
        )
    }
}
