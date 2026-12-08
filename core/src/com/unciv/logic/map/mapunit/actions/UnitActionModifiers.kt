package com.unciv.logic.map.mapunit.actions

import com.unciv.logic.city.City
import com.unciv.logic.map.mapunit.MapUnit
import com.unciv.logic.map.tile.RoadStatus
import com.unciv.models.ruleset.unique.GameContext
import com.unciv.models.ruleset.unique.Unique
import com.unciv.models.ruleset.unique.UniqueType
import com.unciv.models.stats.Stat
import com.unciv.models.stats.Stats
import com.unciv.models.translations.removeConditionals
import com.unciv.models.translations.tr
import com.unciv.ui.components.fonts.FontRulesetIcons
import com.unciv.ui.components.fonts.Fonts
import yairm210.purity.annotations.Readonly
import kotlin.math.ceil

object UnitActionModifiers {
    @Readonly
    fun canUse(unit: MapUnit, actionUnique: Unique): Boolean {
        val usagesLeft = usagesLeft(unit, actionUnique)
        return usagesLeft == null || usagesLeft > 0
    }

    @Readonly
    fun getUsableUnitActionUniques(unit: MapUnit, actionUniqueType: UniqueType, city: City? = null, ignoreConditionals: Boolean = false) =
        unit.getMatchingUniques(actionUniqueType, GameContext(GameContext(unit), city = city).copy(ignoreConditionals = ignoreConditionals))
            .filter { unique -> !unique.hasModifier(UniqueType.UnitActionExtraLimitedTimes) }
            .filter { canUse(unit, it) }

    @Readonly
    private fun getMovementPointsToUse(unit: MapUnit, actionUnique: Unique, defaultAllMovement: Boolean = false): Int {
        if (actionUnique.hasModifier(UniqueType.UnitActionMovementCostAll))
            return unit.getMaxMovement()
        val movementCost = actionUnique.modifiers
            .filter { it.type == UniqueType.UnitActionMovementCost || it.type == UniqueType.UnitActionMovementCostRequired }
            .maxOfOrNull { it.params[0].toInt() }

        if (movementCost != null)
            return movementCost
        return if (defaultAllMovement) unit.getMaxMovement() else 1
    }

    @Readonly
    private fun getMovementPointsRequired(actionUnique: Unique): Int {
        if (actionUnique.hasModifier(UniqueType.UnitActionMovementCostAll))
            return 1
        val movementCostRequired = actionUnique.getModifiers(UniqueType.UnitActionMovementCostRequired)
            .minOfOrNull { it.params[0].toInt() }
        return movementCostRequired ?: 1
    }

    /**Check if the stat costs in this Action Modifier can be spent by the Civ/Closest City without
     * going into the negatives
     * @return Boolean
     */
    @Readonly
    private fun canSpendStatsCost(unit: MapUnit, actionUnique: Unique): Boolean {
        for (conditional in actionUnique.getModifiers(UniqueType.UnitActionStatsCost)) {
            for ((stat, value) in conditional.stats) {
                if (unit.getClosestCity() != null) {
                    if (!unit.getClosestCity()!!.hasStatToBuy(stat, value.toInt())) {
                        return false
                    }
                } else if (stat in Stat.statsWithCivWideField) {
                    if (!unit.civ.hasStatToBuy(stat, value.toInt()))
                        return false
                } else return false // no city to spend the Stat
            }
        }

        return true
    }

    @Readonly
    private fun canSpendChargesCost(unit: MapUnit, actionUnique: Unique): Boolean {
        for (conditional in actionUnique.getModifiers(UniqueType.UnitActionConsumeCharge)) {
            val amount = conditional.params[0].toInt()
            if (unit.curCharges < amount) {
                return false
            }
        }
        return true
    }

    @Readonly
    private fun canSpendStockpileCost(unit: MapUnit, actionUnique: Unique): Boolean {
        for (conditional in actionUnique.getModifiers(UniqueType.UnitActionStockpileCost)) {
            val amount = conditional.params[0].toInt()
            val resourceName = conditional.params[1]
            if (unit.civ.getResourceAmount(resourceName) < amount) {
                return false
            }
        }
        return true
    }

    @Readonly
    private fun canConsumeResourceOnTile(unit: MapUnit, actionUnique: Unique): Boolean {
        val tile = unit.getTile() ?: return false

        for (conditional in actionUnique.getModifiers(UniqueType.UnitActionRemoveFeature)) {
            val featureName = conditional.params[0]
            if (tile.terrainFeatures.filter { it == featureName}.isEmpty()) {
                return false
            }
        }
        for (conditional in actionUnique.getModifiers(UniqueType.UnitActionRemoveResource)) {
            if (tile.tileResource == null || !tile.tileResource!!.matchesFilter(conditional.params[0])) {
                return false
            }
        }
        return true
    }

    /** Checks if this Action Unique can be executed, based on action modifiers
     * @param unit: The specific unit executing the Action
     * @param actionUnique: Unique that defines the Action
     * @return Boolean
     */
    @Readonly
    fun canActivateSideEffects(unit: MapUnit, actionUnique: Unique): Boolean {
        if (!canUse(unit, actionUnique)) return false
        if (getMovementPointsRequired(actionUnique) > ceil(unit.currentMovement).toInt()) return false
        if (!canSpendChargesCost(unit, actionUnique)) return false
        if (!canSpendStatsCost(unit, actionUnique)) return false
        if (!canSpendStockpileCost(unit, actionUnique)) return false
        if (!canConsumeResourceOnTile(unit, actionUnique)) return false
        return true
    }

    fun activateSideEffects(unit: MapUnit, actionUnique: Unique, defaultAllMovement: Boolean = false, triggerChargeSideEffects: Boolean = true, triggerNonChargeSideEffects: Boolean = true) {
        val movementCost = getMovementPointsToUse(unit, actionUnique, defaultAllMovement)
        unit.useMovementPoints(movementCost.toFloat())

        for (conditional in actionUnique.modifiers) {
            when (conditional.type) {
                UniqueType.UnitActionLimitedTimes, UniqueType.UnitActionOnce -> {
                    if (!triggerNonChargeSideEffects) continue
                    if (usagesLeft(unit, actionUnique) == 1
                        && actionUnique.hasModifier(UniqueType.UnitActionAfterWhichConsumed)) {
                        unit.consume()
                        continue
                    }
                    val usagesSoFar = unit.abilityToTimesUsed[actionUnique.text.removeConditionals()] ?: 0
                    unit.abilityToTimesUsed[actionUnique.text.removeConditionals()] = usagesSoFar + 1
                }
                UniqueType.UnitActionStatsCost -> {
                    // do Stat costs, either Civ-wide or local city
                    // should have validated this doesn't send us negative
                    if (!triggerNonChargeSideEffects) continue
                    for ((stat, value) in conditional.stats) {
                        if (stat in Stat.statsWithCivWideField) {
                            unit.civ.addStat(stat, -value.toInt())
                        } else unit.getClosestCity()?.addStat(stat, -value.toInt())
                    }
                }
                UniqueType.UnitActionStockpileCost -> {
                    if (!triggerNonChargeSideEffects) continue
                    val amount = conditional.params[0].toInt()
                    val resourceName = conditional.params[1]
                    val resource = unit.civ.gameInfo.ruleset.tileResources[resourceName]
                    if (resource != null && resource.isStockpiled)
                        unit.civ.gainStockpiledResource(resource, -amount)
                }

                UniqueType.UnitActionRemoveFeature -> {
                    if (!triggerNonChargeSideEffects) continue
                    val featureName = conditional.params[0]
                    val tile = unit.getTile()
                    if (tile != null) {
                        val currentTileImprovement = tile.tileImprovement
                        // We removed a terrain (e.g. Forest) and the improvement (e.g. Lumber mill) requires it!
                        if (currentTileImprovement != null && tile.terrainFeatures.any {
                                currentTileImprovement.terrainsCanBeBuiltOn.contains(it) && it == featureName
                            } && !currentTileImprovement.terrainsCanBeBuiltOn.contains(tile.baseTerrain)
                        ) tile.removeImprovement()

                        if (tile.improvement == featureName) tile.removeImprovement()
                        else {
                            //This will not trigger a production bonus
                            tile.removeTerrainFeature(featureName)
                        }
                    }
                }

                UniqueType.UnitActionRemoveResource -> {
                    if (!triggerNonChargeSideEffects) continue
                    val resourceFilter = conditional.params[0]
                    val tile = unit.getTile()
                    if (tile != null && tile.tileResource != null) {
                        if (tile.tileResource!!.matchesFilter(resourceFilter))
                        {
                            tile.tileResource = null
                            tile.resourceAmount = 0
                        }
                    }
                }
                UniqueType.UnitActionRemovingPromotion -> {
                    if (!triggerNonChargeSideEffects) continue
                    val promotionName = conditional.params[0]
                    // if has a status, remove that instead - the promotion is 'safe'
                    if (unit.hasStatus(promotionName)) {
                        unit.removeStatus(promotionName)
                    } else { // check for real promotion
                        unit.promotions.removePromotion(promotionName)
                    }
                }
                UniqueType.UnitActionConsumeCharge -> {
                    if (!triggerChargeSideEffects) continue
                    val amount = conditional.params[0].toInt()
                    unit.consumeCharges(amount)
                }
                UniqueType.UnitActionConsumeUnit -> {
                    if (!triggerChargeSideEffects) continue
                    unit.consume()
                }
                else -> continue
            }
        }
    }

    /** Returns 'null' if usages are not limited */
    @Readonly
    private fun usagesLeft(unit: MapUnit, actionUnique: Unique): Int?{
        val usagesTotal = getMaxUsages(unit, actionUnique) ?: return null
        val usagesSoFar = unit.abilityToTimesUsed[actionUnique.text.removeConditionals()] ?: 0
        return usagesTotal - usagesSoFar
    }

    @Readonly
    private fun getMaxUsages(unit: MapUnit, actionUnique: Unique): Int? {
        val extraTimes = unit.getMatchingUniques(actionUnique.type!!)
            .filter { it.text.removeConditionals() == actionUnique.text.removeConditionals() }
            .flatMap { unique -> unique.getModifiers(UniqueType.UnitActionExtraLimitedTimes) }
            .sumOf { it.params[0].toInt() }

        val times = actionUnique.getModifiers(UniqueType.UnitActionLimitedTimes)
            .maxOfOrNull { it.params[0].toInt() }
        if (times != null) return times + extraTimes
        if (actionUnique.hasModifier(UniqueType.UnitActionOnce)) return 1 + extraTimes

        return null
    }

    @Readonly
    fun actionTextWithSideEffects(originalText: String, actionUnique: Unique, unit: MapUnit): String {
        val sideEffectString = getSideEffectString(unit, actionUnique)
        if (sideEffectString == "") return originalText
        else return "{$originalText} $sideEffectString"
    }

    @Readonly
    fun getSideEffectString(unit: MapUnit, actionUnique: Unique, defaultAllMovement: Boolean = false): String {
        val effects = ArrayList<String>()

        val maxUsages = getMaxUsages(unit, actionUnique)
        if (maxUsages!=null) effects += "${usagesLeft(unit, actionUnique)}/$maxUsages"

        if (actionUnique.hasModifier(UniqueType.UnitActionStatsCost)) {
            val statCost = Stats()
            for (conditional in actionUnique.getModifiers(UniqueType.UnitActionStatsCost))
                statCost.add(conditional.stats)
            effects += statCost.toStringOnlyIcons(false)
        }

        if (actionUnique.hasModifier(UniqueType.UnitActionStockpileCost)) {
            var stockpileString = ""
            for (conditionals in actionUnique.getModifiers(UniqueType.UnitActionStockpileCost))
                stockpileString += " ${conditionals.params[0].toInt()} {${conditionals.params[1]}}"
            effects += stockpileString.removePrefix(" ") // drop leading space
        }

        if (actionUnique.hasModifier(UniqueType.UnitActionConsumeCharge)) {
            var chargesString = ""
            for (conditionals in actionUnique.getModifiers(UniqueType.UnitActionConsumeCharge))
                chargesString += " ${conditionals.params[0].toInt()}"+Fonts.charges
            effects += chargesString.removePrefix(" ") // drop leading space
        } 

        if (actionUnique.hasModifier(UniqueType.UnitActionRemoveFeature)) {
            var tileFeatureString = ""
            for (conditionals in actionUnique.getModifiers(UniqueType.UnitActionRemoveFeature))
                tileFeatureString += " ${conditionals.params[0]} "
            effects += tileFeatureString.removePrefix(" ") // drop leading space
        }

        if (actionUnique.hasModifier(UniqueType.UnitActionRemoveResource)) {
            var tileResourceString = ""
            for (conditionals in actionUnique.getModifiers(UniqueType.UnitActionRemoveResource))
                tileResourceString += " ${conditionals.params[0]} "
            effects += tileResourceString.removePrefix(" ") // drop leading space
        }
        
        if (actionUnique.hasModifier(UniqueType.UnitActionConsumeUnit)
            || actionUnique.hasModifier(UniqueType.UnitActionAfterWhichConsumed) && usagesLeft(unit, actionUnique) == 1
        ) effects += Fonts.death.toString()
        else effects += getMovementPointsToUse(
            unit,
            actionUnique,
            defaultAllMovement
        ).tr() + Fonts.movement
        
        for (removes in actionUnique.getModifiers(UniqueType.UnitActionRemovingPromotion)) {
            val promotionName = removes.params[0]
            val promotionChar = FontRulesetIcons.rulesetObjectNameToChar[promotionName]
            if (promotionChar != null) effects += "-$promotionChar"
        }

        return if (effects.isEmpty()) ""
        else "(${effects.joinToString { it.tr() }})"
    }
    
    @Readonly
    fun getUseFrequency(unit: MapUnit, actionUnique: Unique?, default: Float): Float {
        val modifier = actionUnique?.modifiersMap?.get(UniqueType.UnitActionPriority)
            ?.firstOrNull { it.conditionalsApply(unit.cache.state) } ?: return default
                
        return modifier.params[0].toFloat()
    }
}
