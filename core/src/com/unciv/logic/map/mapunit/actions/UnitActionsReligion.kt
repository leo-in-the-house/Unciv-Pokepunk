package com.unciv.logic.map.mapunit.actions

import kotlin.math.min
import com.unciv.Constants
import com.unciv.logic.city.City
import com.unciv.logic.civilization.NotificationCategory
import com.unciv.logic.civilization.diplomacy.DiplomacyFlags
import com.unciv.logic.civilization.managers.ReligionState
import com.unciv.logic.map.mapunit.MapUnit
import com.unciv.logic.map.tile.Tile
import com.unciv.models.UnitAction
import com.unciv.models.UnitActionType
import com.unciv.models.ruleset.unique.UniqueTarget
import com.unciv.models.ruleset.unique.UniqueType
import com.unciv.models.stats.Stat
import com.unciv.ui.components.extensions.toPercent
import yairm210.purity.annotations.Readonly
import com.unciv.logic.civilization.NotificationIcon
import com.unciv.models.translations.tr

object UnitActionsReligion {

    internal fun getFoundReligionActions(unit: MapUnit, tile: Tile): Sequence<UnitAction> {
        if (!unit.civ.religionManager.mayFoundReligionAtAll()) return emptySequence()

        val unique = UnitActionModifiers.getUsableUnitActionUniques(unit, UniqueType.MayFoundReligion)
            .firstOrNull() ?: return emptySequence()

        val hasActionModifiers = unique.modifiers.any { it.type?.targetTypes?.contains(
            UniqueTarget.UnitActionModifier
        ) == true }

        return sequenceOf(UnitAction(
            UnitActionType.FoundReligion,

            if (hasActionModifiers) UnitActionModifiers.actionTextWithSideEffects(
                UnitActionType.FoundReligion.value,
                unique,
                unit
            )
            else UnitActionType.FoundReligion.value,
            associatedUnique = unique,
            action = {
                unit.civ.religionManager.foundReligion(unit)

                if (hasActionModifiers) UnitActionModifiers.activateSideEffects(unit, unique)
                else unit.consume()
            }.takeIf { unit.civ.religionManager.mayFoundReligionHere(tile)
                && UnitActionModifiers.canActivateSideEffects(unit, unique)}
        ))
    }

    internal fun getEnhanceReligionActions(unit: MapUnit, tile: Tile): Sequence<UnitAction> {
        if (!unit.civ.religionManager.mayEnhanceReligionAtAll()) return emptySequence()

        val unique = UnitActionModifiers.getUsableUnitActionUniques(unit, UniqueType.MayEnhanceReligion)
            .firstOrNull() ?: return emptySequence()

        val hasActionModifiers = unique.modifiers.any { it.type?.targetTypes?.contains(
            UniqueTarget.UnitActionModifier
        ) == true }

        val baseTitle = "Enhance [${unit.civ.religionManager.religion!!.getReligionDisplayName()}]"
        return sequenceOf(UnitAction(
            UnitActionType.EnhanceReligion,
            title = if (hasActionModifiers) UnitActionModifiers.actionTextWithSideEffects(
                baseTitle,
                unique,
                unit
            )
            else baseTitle,
            associatedUnique = unique,
            action = {
                unit.civ.religionManager.useProphetForEnhancingReligion(unit)
                if (hasActionModifiers) UnitActionModifiers.activateSideEffects(unit, unique)
                else unit.consume()
            }.takeIf { unit.civ.religionManager.mayEnhanceReligionHere(tile)
                && UnitActionModifiers.canActivateSideEffects(unit, unique)}
        ))
    }

    @Readonly
    private fun getPressureAddedFromSpread(unit: MapUnit): Int {
        var pressureAdded = unit.baseUnit.religiousStrength.toFloat()

        unit.forEachMatchingUnique(UniqueType.SpreadReligionStrength, checkCivInfoUniques = true) { unique ->
            pressureAdded *= unique.params[0].toPercent()
        }

        return pressureAdded.toInt()
    }

    internal fun getSpreadReligionActions(unit: MapUnit, tile: Tile): Sequence<UnitAction> {
        if (!unit.civ.religionManager.maySpreadReligionAtAll(unit)) return emptySequence()
        val city = tile.getCity() ?: return emptySequence()

        val newStyleUnique = UnitActionModifiers.getUsableUnitActionUniques(unit, UniqueType.CanSpreadReligion, city)
            .firstOrNull() ?: return emptySequence()
        
        val title = UnitActionModifiers.actionTextWithSideEffects("Spread [${unit.getReligionDisplayName()!!}]",
            newStyleUnique, unit)

        return sequenceOf(UnitAction(
            UnitActionType.SpreadReligion,
            title = title,
            associatedUnique = newStyleUnique,
            action = {
                val followersOfOtherReligions = city.religion.getFollowersOfOtherReligionsThan(unit.religion!!)
                unit.forEachMatchingUnique(UniqueType.StatsWhenSpreading, checkCivInfoUniques = true) { unique ->
                    unit.civ.addStat(Stat.valueOf(unique.params[1]), followersOfOtherReligions * unique.params[0].toInt())
                }
                val previousReligion = city.religion.getMajorityReligion()
                city.religion.addPressure(unit.religion!!, getPressureAddedFromSpread(unit))
                if (unit.hasUnique(UniqueType.RemoveOtherReligions))
                    city.religion.removeAllPressuresExceptFor(unit.religion!!)
                
                val newReligion = city.religion.getMajorityReligion()
                if (previousReligion != newReligion && newReligion != null && city.civ != unit.civ) {
                    city.civ.addNotification("[${unit.civ.civName}]'s [${unit.name}] has converted [${city.name}] to [${newReligion.name}]!", NotificationCategory.Religion)
                }

                UnitActionModifiers.activateSideEffects(unit, newStyleUnique)

                if (city.civ != unit.civ // Set flag only if they don't want our religion, which is when they can get their own
                    && (city.civ.religionManager.remainingFoundableReligions() != 0 || city.civ.religionManager.religionState > ReligionState.Pantheon))
                    city.civ.getDiplomacyManager(unit.civ)!!.setFlag(DiplomacyFlags.SpreadReligionInOurCities, 30, true)

                if (city.civ.isCityState) {
                    unit.getMatchingUniques(UniqueType.SpreadsInfluenceWithReligion).firstOrNull()?.let { unique ->
                        val influenceAmount = unique.params[0].toFloat()
                        city.civ.getDiplomacyManager(unit.civ)!!.addInfluence(influenceAmount)
                        unit.civ.addNotification(
                            "Your [${unit.name}] has earned [${influenceAmount.tr()}] influence with [${city.civ.civName}]!",
                            NotificationCategory.General, city.civ.civName, NotificationIcon.Gold, NotificationIcon.Culture)
                    }
                }
            }.takeIf { unit.civ.religionManager.maySpreadReligionNow(unit)
                && UnitActionModifiers.canActivateSideEffects(unit, newStyleUnique)}
        ))
    }


    internal fun getSpreadReligionInRadiusActions(unit: MapUnit, tile: Tile): Sequence<UnitAction> {
        if (!unit.civ.religionManager.maySpreadReligionAtAll(unit)) return emptySequence()

        val newStyleUnique = UnitActionModifiers.getUsableUnitActionUniques(unit, UniqueType.CanSpreadReligionInRadius, ignoreConditionals = true)
            .firstOrNull() ?: return emptySequence()
        
        val cityFilter = newStyleUnique.params[0]
        val radius = newStyleUnique.params[1].toInt()
        val ourReligion = unit.religion ?: return emptySequence()

        val title = UnitActionModifiers.actionTextWithSideEffects("Spread [$ourReligion] to cities in radius",
            newStyleUnique, unit)

        /** Cities whose City Centers are within [radius] of [from], matching [cityFilter],
         *  not already following our religion, and not protected by an inquisitor. */
        @Readonly
        fun affectedCities(from: Tile): List<City> =
            unit.civ.gameInfo.getCities()
                .filter { it.getCenterTile().aerialDistanceTo(from) <= radius &&
                    it.matchesFilter(cityFilter, unit.civ)
                    && it.religion.getMajorityReligion()?.name != ourReligion 
                    && !it.religion.isProtectedByInquisitor(ourReligion) }
                .toList()

        return sequenceOf(UnitAction(
            UnitActionType.SpreadReligionInRadius,
            title = title,
            associatedUnique = newStyleUnique,
            action = {
                affectedCities(tile).forEach { city ->
                    val followersOfOtherReligions = city.religion.getFollowersOfOtherReligionsThan(ourReligion)
                    unit.forEachMatchingUnique(UniqueType.StatsWhenSpreading, checkCivInfoUniques = true) { unique ->
                        unit.civ.addStat(Stat.valueOf(unique.params[1]), followersOfOtherReligions * unique.params[0].toInt())
                    }
                    val previousReligion = city.religion.getMajorityReligion()
                    city.religion.addPressure(ourReligion, getPressureAddedFromSpread(unit))
                    if (unit.hasUnique(UniqueType.RemoveOtherReligions))
                        city.religion.removeAllPressuresExceptFor(ourReligion)
                    val newReligion = city.religion.getMajorityReligion()
                    if (previousReligion != newReligion && newReligion != null && city.civ != unit.civ) {
                        city.civ.addNotification("[${unit.civ.civName}]'s [${unit.name}] has converted [${city.name}] to [${newReligion.name}]!", NotificationCategory.Religion)
                    }

                    // Grant influence to city-states when spreading religion
                    if (city.civ.isCityState) {
                        unit.getMatchingUniques(UniqueType.SpreadsInfluenceWithReligion).firstOrNull()?.let { unique ->
                            val influenceAmount = unique.params[0].toFloat()
                            city.civ.getDiplomacyManager(unit.civ)!!.addInfluence(influenceAmount)
                            unit.civ.addNotification(
                                "Your [${unit.name}] has earned [${influenceAmount.tr()}] influence with [${city.civ.civName}]!",
                                NotificationCategory.General, city.civ.civName, NotificationIcon.Gold, NotificationIcon.Culture)
                        }
                    }
                }
                UnitActionModifiers.activateSideEffects(unit, newStyleUnique)
                // Diplomatic penalty toward civs whose cities we converted
                affectedCities(tile)
                    .filter { it.civ != unit.civ }
                    .filter { it.religion.getMajorityReligion()?.name != ourReligion }
                    .forEach { city ->
                        if (city.civ.religionManager.remainingFoundableReligions() != 0
                            || city.civ.religionManager.religionState > ReligionState.Pantheon)
                            city.civ.getDiplomacyManager(unit.civ)!!.setFlag(DiplomacyFlags.SpreadReligionInOurCities, 30, true)
                    }
            }.takeIf {
                affectedCities(tile).isNotEmpty()
                    && UnitActionModifiers.canActivateSideEffects(unit, newStyleUnique)
            }
        ))
    }


    internal fun getRemoveHeresyActions(unit: MapUnit, tile: Tile): Sequence<UnitAction> {
        if (!unit.civ.gameInfo.isReligionEnabled()) return emptySequence()
        val religion = unit.civ.gameInfo.religions[unit.religion] ?: return emptySequence()
        if (religion.isPantheon()) return emptySequence()

        val city = tile.getCity() ?: return emptySequence()
        // Only allow the action if the city actually has any foreign religion
        // This will almost be always due to pressure from cities close-by
        if (city.religion.getPressures().none { it.key != unit.religion!! }) return emptySequence()

        val newStyleUnique = UnitActionModifiers.getUsableUnitActionUniques(unit, UniqueType.CanRemoveHeresy, city).firstOrNull()
        val hasNewStyleAbility = newStyleUnique != null

        if (!hasNewStyleAbility) return emptySequence()

        val title =
            UnitActionModifiers.actionTextWithSideEffects("Remove Heresy", newStyleUnique, unit)

        return sequenceOf(UnitAction(
            UnitActionType.RemoveHeresy,
            title = title,
            associatedUnique = newStyleUnique,
            action = {
                val removesAllOtherReligions = unit.hasUnique(UniqueType.RemovesHeresyRemovesAll)
                val convertsHeresy = unit.hasUnique(UniqueType.ConvertsHeresy)

                if (removesAllOtherReligions) {
                    val pressures = city.religion.getPressures()
                    var pressureToConvert = 0
                    if (convertsHeresy) {
                        pressureToConvert = pressures.keys
                            .filter { it != unit.religion!! && it != Constants.noReligionName }
                            .sumOf { pressures[it] ?: 0 }
                    }
                    city.religion.removeAllPressuresExceptFor(unit.religion!!)
                    if (convertsHeresy && pressureToConvert > 0) {
                        city.religion.addPressure(unit.religion!!, pressureToConvert)
                    }
                }
                else {
                    //Remove only pressure from each other religion equal to the unit's Spread Strength
                    val pressureToRemove = getPressureAddedFromSpread(unit)
                    val pressures = city.religion.getPressures()
                    for (religionName in city.religion.getPressures().keys) {
                        if (religionName != unit.religion!! && religionName != Constants.noReligionName) {
                            val currentPressure = pressures[religionName] ?: 0
                            if (currentPressure > 0) {
                                city.religion.removePressure(religionName, pressureToRemove)
                                if (convertsHeresy) {
                                    val removed = min(currentPressure, pressureToRemove)
                                    city.religion.addPressure(unit.religion!!, removed)
                                }
                            }
                        }
                    }
                }
                if (city.religion.religionThisIsTheHolyCityOf != null) {
                    val holyCityReligion = unit.civ.gameInfo.religions[city.religion.religionThisIsTheHolyCityOf]!!
                    if (city.religion.religionThisIsTheHolyCityOf != unit.religion && !city.religion.isBlockedHolyCity) {
                        holyCityReligion.foundingCiv.addNotification("An [${unit.baseUnit.name}] has removed your religion [${holyCityReligion.getReligionDisplayName()}] from its Holy City [${city.name}]!", NotificationCategory.Religion)
                        city.religion.isBlockedHolyCity = true
                    } else if (city.religion.religionThisIsTheHolyCityOf == unit.religion && city.religion.isBlockedHolyCity) {
                        holyCityReligion.foundingCiv.addNotification("An [${unit.baseUnit.name}] has restored [${city.name}] as the Holy City of your religion [${holyCityReligion.getReligionDisplayName()}]!", NotificationCategory.Religion)
                        city.religion.isBlockedHolyCity = false
                    }
                }
                UnitActionModifiers.activateSideEffects(unit, newStyleUnique)
            }.takeIf { UnitActionModifiers.canActivateSideEffects(unit, newStyleUnique)}
        ))
    }
}
