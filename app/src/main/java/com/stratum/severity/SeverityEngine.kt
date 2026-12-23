package com.stratum.severity

/**
 * Industrial Equipment Criticality Tiers for Offshore Rig Environments
 */
enum class EquipmentCriticality(val label: String, val weight: Float) {
    TIER_1_CRITICAL("Tier 1: Safety/Production Critical (Wellhead, High-Pressure Gas, Seawater Lift)", 1.0f),
    TIER_2_ESSENTIAL("Tier 2: Production Essential (Mud Circulation, Air Compressor, Power Gen)", 0.65f),
    TIER_3_UTILITY("Tier 3: Auxiliary / Utility (Deck Walkways, Storage Racks, Handrails)", 0.35f);

    companion object {
        fun fromId(machineId: String): EquipmentCriticality {
            val upper = machineId.uppercase()
            return when {
                upper.contains("WELL") || upper.contains("GAS") || upper.contains("PRESSURE") || 
                upper.contains("LIFT") || upper.contains("BOP") || upper.contains("VALVE-HP") -> TIER_1_CRITICAL
                upper.contains("PUMP") || upper.contains("MUD") || upper.contains("COMPRESS") || 
                upper.contains("GEN") || upper.contains("TURBINE") || upper.contains("MOTOR") -> TIER_2_ESSENTIAL
                else -> TIER_3_UTILITY
            }
        }
    }
}

/**
 * Standardized Action Severity Levels for Offshore Inspections
 */
enum class SeverityLevel(val label: String, val badgeColorHex: String, val alertRequired: Boolean) {
    CRITICAL("CRITICAL HAZARD", "#EF4444", true),            // Immediate halt / emergency notification
    HIGH("HIGH RISK", "#F59E0B", false),                   // Action required within current 12hr shift
    MEDIUM("MEDIUM CONCERN", "#3B82F6", false),            // Schedule for NDT review
    LOW("LOW / ROUTINE", "#10B981", false),                // Log in regular maintenance cycle
    REQUIRES_INSPECTION("REQUIRES INSPECTION", "#EAB308", false), // Uncertain ML prediction -> human review fallback
    SOUND("SOUND EQUIPMENT", "#22C55E", false);            // Normal operating condition
}

/**
 * Result of explainable severity decision evaluation
 */
data class SeverityRecommendation(
    val level: SeverityLevel,
    val riskScore: Float,
    val defectClass: String,
    val confidence: Float,
    val equipmentCriticality: EquipmentCriticality,
    val machineId: String,
    val rationale: String,
    val protocolGuidance: String,
    val disclaimer: String = "DECISION-SUPPORT RECOMMENDATION ONLY: Not a certified engineering structural assessment."
)

/**
 * Explainable Severity Decision Engine.
 *
 * Separates ML Defect Detection from Engineering Risk/Severity Assessment.
 *
 * Formula:
 *   Risk Score R = Confidence * DefectCategoryWeight * EquipmentCriticalityWeight
 *
 * Risk Thresholds:
 *   R >= 0.65 -> CRITICAL
 *   0.42 <= R < 0.65 -> HIGH
 *   0.20 <= R < 0.42 -> MEDIUM
 *   R < 0.20 -> LOW
 */
object SeverityEngine {

    const val DEFAULT_CONFIDENCE_THRESHOLD = 0.65f
    const val DEFAULT_MIN_DETECTION_FLOOR = 0.35f

    // Relative hazard weights based on offshore failure mechanics
    private val DEFECT_WEIGHTS = mapOf(
        "STRUCTURAL_CRACK" to 1.00f,     // Rapid catastrophic fracture propagation
        "WELD_DEFECT" to 0.85f,          // Joint failure under dynamic rig vibration
        "PITTING_CAVITATION" to 0.80f,   // High-velocity wall puncture & pinhole leaks
        "CORROSION_RUST" to 0.75f,       // Progressive structural section-loss
        "SURFACE_DAMAGE" to 0.40f,       // Mechanical scratch/dent, coating breach
        "SOUND_EQUIPMENT" to 0.00f       // No defect detected
    )

    /**
     * Resolves display labels ("Corrosion & Rust", "Weld Anomaly", etc.) or canonical
     * taxonomy strings ("CORROSION_RUST", "WELD_DEFECT", etc.) to canonical taxonomy keys.
     */
    fun normalizeDefectKey(rawLabel: String): String {
        val upper = rawLabel.trim().uppercase()
        if (DEFECT_WEIGHTS.containsKey(upper)) return upper
        return when {
            upper.contains("SOUND") || upper == "NO DEFECT" || upper == "NONE" -> "SOUND_EQUIPMENT"
            upper.contains("CRACK") || upper.contains("FRACTURE") || upper.contains("SPALL") -> "STRUCTURAL_CRACK"
            upper.contains("WELD") -> "WELD_DEFECT"
            upper.contains("PIT") || upper.contains("CAVITAT") -> "PITTING_CAVITATION"
            upper.contains("CORRO") || upper.contains("RUST") || upper.contains("OXID") || upper.contains("EFFLOR") -> "CORROSION_RUST"
            upper.contains("SURFACE") || upper.contains("DAMAGE") || upper.contains("DENT") || upper.contains("SCRATCH") || upper.contains("ALIGN") -> "SURFACE_DAMAGE"
            else -> upper
        }
    }

    fun evaluate(
        defectClass: String,
        confidence: Float,
        machineId: String,
        explicitCriticality: EquipmentCriticality? = null,
        confidenceThreshold: Float = DEFAULT_CONFIDENCE_THRESHOLD
    ): SeverityRecommendation {
        val normClass = normalizeDefectKey(defectClass)
        val criticality = explicitCriticality ?: EquipmentCriticality.fromId(machineId)
        val defectWeight = DEFECT_WEIGHTS[normClass] ?: 0.50f

        if (normClass == "SOUND_EQUIPMENT" && confidence >= confidenceThreshold) {
            return SeverityRecommendation(
                level = SeverityLevel.SOUND,
                riskScore = 0.0f,
                defectClass = defectClass,
                confidence = confidence,
                equipmentCriticality = criticality,
                machineId = machineId,
                rationale = "Equipment surface inspected as sound/normal (confidence: ${(confidence * 100).toInt()}% >= ${(confidenceThreshold * 100).toInt()}% threshold).",
                protocolGuidance = "No remediation required. Logged in routine inspection audit trail."
            )
        }

        // Uncertain prediction fallback: confidence below configurable threshold or explicitly flagged
        if (confidence < confidenceThreshold || defectClass.uppercase().contains("REQUIRES_INSPECTION")) {
            val tentativeRisk = confidence * defectWeight * criticality.weight
            return SeverityRecommendation(
                level = SeverityLevel.REQUIRES_INSPECTION,
                riskScore = tentativeRisk,
                defectClass = if (defectClass.uppercase().contains("REQUIRES_INSPECTION")) defectClass else "REQUIRES_INSPECTION ($defectClass)",
                confidence = confidence,
                equipmentCriticality = criticality,
                machineId = machineId,
                rationale = "REQUIRES_INSPECTION: Model confidence (${"%.1f".format(confidence * 100)}%) is below the autonomous acceptance threshold (${"%.1f".format(confidenceThreshold * 100)}%) for candidate class '$defectClass' ($normClass).",
                protocolGuidance = "MANUAL INSPECTION REQUIRED: Uncertain AI prediction. Capture closer well-lit frame or perform direct visual/NDT verification before clearing asset."
            )
        }

        // Calculate combined risk score
        val riskScore = confidence * defectWeight * criticality.weight

        val (level, guidance) = when {
            riskScore >= 0.65f -> Pair(
                SeverityLevel.CRITICAL,
                "IMMEDIATE ACTION REQUIRED: Isolate equipment or establish safety perimeter. Broadcast priority alert to Site Supervisor."
            )
            riskScore >= 0.42f -> Pair(
                SeverityLevel.HIGH,
                "URGENT REVIEW: Flag for senior NDT auditor verification within current shift. Restrict heavy operational load."
            )
            riskScore >= 0.20f -> Pair(
                SeverityLevel.MEDIUM,
                "SCHEDULED MAINTENANCE: Record baseline defect geometry in rig registry. Re-inspect during weekly PM schedule."
            )
            else -> Pair(
                SeverityLevel.LOW,
                "MONITOR: Minor surface anomaly. Document in asset history log; monitor for active progression."
            )
        }

        val rationale = buildString {
            append("Risk Score: ${(riskScore * 100).toInt()}/100 [")
            append("Defect: $defectClass (weight: ${"%.2f".format(defectWeight)}), ")
            append("Confidence: ${"%.1f".format(confidence * 100)}%, ")
            append("Asset: ${criticality.label.split(":")[0]}]")
        }

        return SeverityRecommendation(
            level = level,
            riskScore = riskScore,
            defectClass = defectClass,
            confidence = confidence,
            equipmentCriticality = criticality,
            machineId = machineId,
            rationale = rationale,
            protocolGuidance = guidance
        )
    }
}
