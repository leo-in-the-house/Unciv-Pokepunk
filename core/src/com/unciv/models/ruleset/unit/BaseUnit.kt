package com.unciv.models.ruleset.unit

import com.unciv.Constants
import com.unciv.logic.GameInfo
import com.unciv.logic.MultiFilter
import com.unciv.logic.city.City
import com.unciv.logic.city.CityConstructions
import com.unciv.logic.civilization.Civilization
import com.unciv.logic.map.mapunit.MapUnit
import com.unciv.logic.map.tile.Tile
import com.unciv.models.Counter
import com.unciv.models.ruleset.INonPerpetualConstruction
import com.unciv.models.ruleset.RejectionReason
import com.unciv.models.ruleset.RejectionReasonType
import com.unciv.models.ruleset.Ruleset
import com.unciv.models.ruleset.RulesetObject
import com.unciv.models.ruleset.unique.Conditionals
import com.unciv.models.ruleset.unique.GameContext
import com.unciv.models.ruleset.unique.Unique
import com.unciv.models.ruleset.unique.UniqueMap
import com.unciv.models.ruleset.unique.UniqueTarget
import com.unciv.models.ruleset.unique.UniqueType
import com.unciv.models.stats.Stat
import com.unciv.ui.components.extensions.getNeedMoreAmountString
import com.unciv.ui.components.extensions.toPercent
import com.unciv.ui.objectdescriptions.BaseUnitDescriptions
import com.unciv.ui.objectdescriptions.BaseUnitDescriptions.getBaseUnitCivilopediaTextLines
import com.unciv.ui.screens.civilopediascreen.FormattedLine
import com.unciv.utils.yieldIfNotNull
import yairm210.purity.annotations.Cache
import yairm210.purity.annotations.LocalState
import yairm210.purity.annotations.Readonly
import kotlin.math.min
import kotlin.math.pow

// This is BaseUnit because Unit is already a base Kotlin class and to avoid mixing the two up

/** This is the basic info of the units, as specified in Units.json,
 in contrast to MapUnit, which is a specific unit of a certain type that appears on the map */
class BaseUnit : RulesetObject(), INonPerpetualConstruction {

    override var cost: Int = -1
    override var hurryCostModifier: Int = 0
    var supplyCost: Int = 1
    var movement: Int = 0
    var charges: Int = 0
    var attackStrength: Int = 0
    var defenseStrength: Int = 0
    var religiousStrength: Int = 0
    var minimumRange: Int = 0
    var range: Int = 0
    var interceptRange = 0
    var unitType: String = ""
    var secondaryUnitType: String = "" //This is only used for promotions!

    val type by lazy { ruleset.unitTypes[unitType]
        ?: throw Exception("Unit $name has unit type $unitType which is not present in ruleset!") }
    val secondaryType by lazy { ruleset.unitTypes[secondaryUnitType] } //Can be null
    override var requiredTech: String? = null
    var requiredResource: String? = null
    var requiredResourceAmount: Int = 1

    override fun getUniqueTarget() = UniqueTarget.Unit

    var replacementTextForUniques = ""
    var promotions = HashSet<String>()
    var obsoleteTech: String? = null
    
    @Readonly fun techsThatObsoleteThis(): Sequence<String> = if (obsoleteTech == null) emptySequence() else sequenceOf(obsoleteTech!!)
    @Readonly fun techsAtWhichAutoUpgradeInProduction(): Sequence<String> = techsThatObsoleteThis()
    @Readonly fun techsAtWhichNoLongerAvailable(): Sequence<String> = techsThatObsoleteThis()
    var upgradesTo: String? = null
    var replaces: String? = null
    var uniqueTo: String? = null
    var selectSound: String? = null
    var attackSound: String? = null


    @Transient
    val costFunctions = BaseUnitCost(this)

    lateinit var ruleset: Ruleset
        private set

    fun setRuleset(ruleset: Ruleset) {
        this.ruleset = ruleset
        val list = ArrayList(uniques)
        list.addAll(ruleset.globalUniques.unitUniques)
        list.addAll(type.uniques)
        rulesetUniqueObjects = uniqueObjectsProvider(list)
        rulesetUniqueMap = uniqueMapProvider(rulesetUniqueObjects) // Has global uniques by the unique objects already
    }

    @Transient
    var rulesetUniqueObjects: List<Unique> = ArrayList()
        private set

    @Transient
    var rulesetUniqueMap: UniqueMap = UniqueMap()
        private set

    /** Generate short description as comma-separated string for Technology description "Units enabled" and GreatPersonPickerScreen */
    fun getShortDescription(uniqueExclusionFilter: Unique.() -> Boolean = {false}) = BaseUnitDescriptions.getShortDescription(this, uniqueExclusionFilter)

    /** Generate description as multi-line string for CityScreen addSelectedConstructionTable
     * @param city Supplies civInfo to show available resources after resource requirements */
    @Readonly fun getDescription(city: City): String = BaseUnitDescriptions.getDescription(this, city)

    override fun makeLink() = "Unit/$name"

    override fun getCivilopediaTextLines(ruleset: Ruleset): List<FormattedLine> = getBaseUnitCivilopediaTextLines(ruleset)

    override fun getSortGroup(ruleset: Ruleset): Int = ruleset.technologies[requiredTech]?.era(ruleset)?.eraNumber ?: 100
    override fun getSubCategory(ruleset: Ruleset): String? = ruleset.technologies[requiredTech]?.era(ruleset)?.name ?: "Other"

    @Readonly
    override fun isUnavailableBySettings(gameInfo: GameInfo) =
        super<INonPerpetualConstruction>.isUnavailableBySettings(gameInfo) ||
        (!gameInfo.gameParameters.nuclearWeaponsEnabled && isNuclearWeapon())

    @Readonly
    fun getUpgradeUnits(gameContext: GameContext = GameContext.EmptyState): Sequence<String> {
        return sequence {
            yieldIfNotNull(upgradesTo)
            for (unique in getMatchingUniques(UniqueType.CanUpgrade, gameContext))
                yield(unique.params[0])
        }
    }

    @Readonly
    fun getRulesetUpgradeUnits(gameContext: GameContext = GameContext.EmptyState): Sequence<BaseUnit> {
        return sequence {
            for (unit in getUpgradeUnits(gameContext))
                yieldIfNotNull(ruleset.units[unit])
        }
    }

    @Readonly @Suppress("purity") // technically DOES increase gameInfo.lastUnitId...
    fun newMapUnit(civInfo: Civilization, unitId: Int? = null): MapUnit {
        @LocalState val unit = MapUnit()
        
        unit.name = name
        unit.civ = civInfo
        unit.owner = civInfo.civID
        unit.id = unitId ?: civInfo.gameInfo.getNextUnitId()
        unit.curCharges = charges

        // must be after setting name & civInfo because it sets the baseUnit according to the name
        // and the civInfo is required for using `hasUnique` when determining its movement options
        unit.setTransients(civInfo.gameInfo.ruleset)

        //Add additional charges
        unit.curCharges += getMatchingUniques(UniqueType.Charges, GameContext(civInfo, unit = unit)).sumOf { it.params[0].toInt() } +
            civInfo.getMatchingUniques(UniqueType.Charges, GameContext(civInfo, unit = unit)).sumOf { it.params[0].toInt() }
        
        return unit
    }

    @Readonly
    override fun hasUnique(uniqueType: UniqueType, state: GameContext?): Boolean {
        val gameContext = state ?: GameContext.EmptyState
        return if (::ruleset.isInitialized) rulesetUniqueMap.hasUnique(uniqueType, gameContext)
        else super<RulesetObject>.hasUnique(uniqueType, gameContext)
    }

    @Readonly
    override fun hasTagUnique(uniqueTag: String, state: GameContext?): Boolean {
        val gameContext = state ?: GameContext.EmptyState
        return if (::ruleset.isInitialized) rulesetUniqueMap.hasUnique(uniqueTag, gameContext)
        else super<RulesetObject>.hasTagUnique(uniqueTag, gameContext)
    }

    @Readonly
    override fun hasTagUnique(uniqueTag: String): Boolean {
        return if (::ruleset.isInitialized) rulesetUniqueMap.hasTagUnique(uniqueTag)
        else super<RulesetObject>.hasTagUnique(uniqueTag)
    }

    /** Allows unique functions (getMatchingUniques, hasUnique) to "see" uniques from the UnitType */
    @Readonly
    override fun getMatchingUniques(uniqueType: UniqueType, state: GameContext): Sequence<Unique> {
        return if (::ruleset.isInitialized) rulesetUniqueMap.getMatchingUniques(uniqueType, state)
        else super<RulesetObject>.getMatchingUniques(uniqueType, state)
    }

    /** Allows unique functions (getMatchingUniques, hasUnique) to "see" uniques from the UnitType */
    @Readonly
    override fun getMatchingTagUniques(uniqueTag: String, state: GameContext): Sequence<Unique> {
        return if (::ruleset.isInitialized) rulesetUniqueMap.getMatchingTagUniques(uniqueTag, state)
        else super<RulesetObject>.getMatchingTagUniques(uniqueTag, state)
    }

    /** Allows unique functions (forEachMatchingUnique) to "see" uniques from the UnitType */
    @Readonly
    override fun forEachMatchingUnique(uniqueType: UniqueType, gameContext: GameContext, filter: (Unique) -> Boolean, op: (Unique) -> Unit) {
        if (::ruleset.isInitialized) rulesetUniqueMap.forEachMatchingUnique(uniqueType, gameContext, filter, op)
        else super<RulesetObject>.forEachMatchingUnique(uniqueType, gameContext, filter, op)
    }

    /** Allows unique functions (forEachMatchingUnique) to "see" uniques from the UnitType */
    @Readonly
    override fun forEachMatchingUnique(uniqueType: UniqueType, gameContext: GameContext, op: (Unique) -> Unit) {
        if (::ruleset.isInitialized) rulesetUniqueMap.forEachMatchingUnique(uniqueType, gameContext, op)
        else super<RulesetObject>.forEachMatchingUnique(uniqueType, gameContext, op)
    }

    override fun getProductionCost(civInfo: Civilization, city: City?): Int  = costFunctions.getProductionCost(civInfo, city)

    override fun canBePurchasedWithStat(city: City?, stat: Stat): Boolean {
        if (city == null) return super.canBePurchasedWithStat(null, stat)
        if (hasUnique(UniqueType.CannotBePurchased)) return false
        if (getRejectionReasons(city.cityConstructions).any {
                it.type != RejectionReasonType.Unbuildable
                    && it.type != RejectionReasonType.ConsumesResources
            })
            return false
        if (costFunctions.canBePurchasedWithStat(city, stat)) return true
        return super.canBePurchasedWithStat(city, stat)
    }

    override fun getBaseBuyCost(city: City, stat: Stat): Float? {
        val specificCost = costFunctions.getBaseBuyCosts(city, stat).minOrNull()
        if (specificCost != null) return specificCost
        return super.getBaseBuyCost(city, stat)
    }

    override fun getStatBuyCost(city: City, stat: Stat): Int? = costFunctions.getStatBuyCost(city, stat)

    @Readonly fun getDisbandGold(civInfo: Civilization) = getBaseGoldCost(civInfo, null).toInt() / 20

    override fun shouldBeDisplayed(cityConstructions: CityConstructions): Boolean {
        val rejectionReasons = getRejectionReasons(cityConstructions)

        if (hasUnique(UniqueType.ShowsWhenUnbuilable, cityConstructions.city.state) &&
            rejectionReasons.none { it.isNeverVisible() })
            return true

        if (rejectionReasons.none { !it.shouldShow }) return true
        if (canBePurchasedWithAnyStat(cityConstructions.city)
            && rejectionReasons.all { it.type == RejectionReasonType.Unbuildable
                || it.type == RejectionReasonType.ConsumesResources }) return true
        return false
    }
    
    override fun getRejectionReasons(cityConstructions: CityConstructions): Sequence<RejectionReason> =
        getRejectionReasons(cityConstructions.city.civ, cityConstructions.city)
    
    @Readonly
    fun getRejectionReasonsForBarbarians(
        civ: Civilization,
        tile: Tile? = null,
    ): Sequence<RejectionReason> = sequence {

        val stateForConditionals = civ.state
        
        for (unique in getMatchingUniques(UniqueType.OnlyAvailable, GameContext.IgnoreConditionals))
            yieldAll(canSpawnBarbarianAtTile(unique, civ, tile))

        for (unique in getMatchingUniques(UniqueType.CanOnlyBeBuiltWhen, GameContext.IgnoreConditionals))
            yieldAll(canSpawnBarbarianAtTile(unique, civ, tile))

        for (requiredTech: String in requiredTechs())
            if (!civ.tech.isResearched(requiredTech))
                yield(RejectionReasonType.RequiresTech.toInstance("$requiredTech not researched"))

        for (obsoleteTech: String in techsAtWhichNoLongerAvailable())
            if (civ.tech.isResearched(obsoleteTech))
                yield(RejectionReasonType.Obsoleted.toInstance("Obsolete by $obsoleteTech"))

        if (hasUnique(UniqueType.Unbuildable, stateForConditionals))
            yield(RejectionReasonType.Unbuildable.toInstance())
        
        if (getMatchingUniques(UniqueType.MaxNumberBuildable, stateForConditionals).any {
                civ.civConstructions.countConstructedObjects(this@BaseUnit) >= it.params[0].toInt()
            })
            yield(RejectionReasonType.MaxNumberBuildable.toInstance())
    }

    @Readonly
    fun getRejectionReasons(
        civ: Civilization,
        city: City? = null,
        additionalResources: Counter<String> = Counter.ZERO
    ): Sequence<RejectionReason> = sequence {

        val stateForConditionals = city?.state ?: civ.state

        if (city != null && isWaterUnit && !isAmphibiousUnit() && !city.isNaval())
            yield(RejectionReasonType.WaterUnitsInCoastalCities.toInstance())

        for (unique in getMatchingUniques(UniqueType.OnlyAvailable, GameContext.IgnoreConditionals))
            yieldAll(notMetRejections(unique, civ, city))

        for (unique in getMatchingUniques(UniqueType.CanOnlyBeBuiltWhen, GameContext.IgnoreConditionals))
            yieldAll(notMetRejections(unique, civ, city, true))

        for (unique in getMatchingUniques(UniqueType.Unavailable, stateForConditionals))
            yield(RejectionReasonType.ShouldNotBeDisplayed.toInstance())
        
        //We don't have access to unit supply modifier uniques on BaseUnit, so let's just let players build a unit that potentially exceeds the supply
        //They'll eat a production penalty as punishment anyways
        if (civ.stats.getUnitSupply() <= civ.stats.getUnitSupplyConsumption())
            yield(RejectionReasonType.OutOfSupply.toInstance())

        if (city != null)
            for (unique in getMatchingUniques(UniqueType.RequiresPopulation))
                if (unique.params[0].toInt() > city.population.population)
                    yield(RejectionReasonType.PopulationRequirement.toInstance(unique.getDisplayText()))

        for (requiredTech: String in requiredTechs())
            if (!civ.tech.isResearched(requiredTech))
                yield(RejectionReasonType.RequiresTech.toInstance("$requiredTech not researched"))
        
        for (obsoleteTech: String in techsAtWhichNoLongerAvailable())
            if (civ.tech.isResearched(obsoleteTech))
                yield(RejectionReasonType.Obsoleted.toInstance("Obsolete by $obsoleteTech"))

        if (uniqueTo != null && !civ.matchesFilter(uniqueTo!!, stateForConditionals))
            yield(RejectionReasonType.UniqueToOtherNation.toInstance("Unique to $uniqueTo"))
        if (civ.cache.uniqueUnits.any { it.replaces == name })
            yield(RejectionReasonType.ReplacedByOurUnique.toInstance("Our unique unit replaces this"))

        if (civ.gameInfo.isUnavailableBySettingsCached(this@BaseUnit))
            yield(RejectionReasonType.DisabledBySetting.toInstance())

        if (hasUnique(UniqueType.Unbuildable, stateForConditionals))
            yield(RejectionReasonType.Unbuildable.toInstance())

        if ((civ.isCityState || civ.isOneCityChallenger()) && hasUnique(UniqueType.FoundCity, GameContext.IgnoreConditionals))
            yield(RejectionReasonType.NoSettlerForOneCityPlayers.toInstance())

        if (getMatchingUniques(UniqueType.MaxNumberBuildable, stateForConditionals).any {
                civ.civConstructions.countConstructedObjects(this@BaseUnit, city) >= it.params[0].toInt()
            })
            yield(RejectionReasonType.MaxNumberBuildable.toInstance())

        if (!civ.isBarbarian) { // Barbarians don't need resources
            val civResources = Counter(civ.getCivResourcesByName()) + additionalResources
            for ((resource, requiredAmount) in getResourceRequirementsPerTurn(stateForConditionals)) {
                val availableAmount = civResources[resource]
                if (availableAmount < requiredAmount) {
                    val message = resource.getNeedMoreAmountString(requiredAmount - availableAmount)
                    yield(RejectionReasonType.ConsumesResources.toInstance(message))
                }
            }

            // If we've already paid the unit costs, we don't need to pay it again
            if (city == null || city.cityConstructions.getWorkDone(name) == 0)
                for ((resourceName, amount) in getStockpiledResourceRequirements(stateForConditionals)) {
                    val availableResources = city?.getAvailableResourceAmount(resourceName) ?: civ.getResourceAmount(resourceName)
                    if (availableResources < amount)
                        yield(RejectionReasonType.ConsumesResources.toInstance(resourceName.getNeedMoreAmountString(amount - availableResources)))
                }
        }

        for (unique in civ.getMatchingUniques(UniqueType.CannotBuildUnits, stateForConditionals))
            if (this@BaseUnit.matchesFilter(unique.params[0], stateForConditionals)) {
                yield(RejectionReasonType.CannotBeBuilt.toInstance())
            }

        if (city != null && isAirUnit() && !canUnitEnterTile(city)) {
            // Not actually added to civ so doesn't require destroy
            yield(RejectionReasonType.NoPlaceToPutUnit.toInstance())
        }
    }
    
    @Readonly @Suppress("purity") // Good suppression - we cheat by creating a unit
    fun canUnitEnterTile(city: City): Boolean {
        val fakeUnit = newMapUnit(city.civ, Constants.NO_ID)
        return fakeUnit.movement.canMoveTo(city.getCenterTile())
    }

    /**
     * Copy of [com.unciv.models.ruleset.Building.notMetRejections] to handle inverted conditionals.
     * Also custom handles [UniqueType.ConditionalBuildingBuiltAmount], and
     * [UniqueType.ConditionalBuildingBuiltAll]
     */
    @Readonly
    private fun notMetRejections(unique: Unique, civ: Civilization, city: City?, built: Boolean=false): Sequence<RejectionReason> = sequence {
        for (conditional in unique.modifiers) {
            // We yield a rejection only when conditionals are NOT met
            if (Conditionals.conditionalApplies(unique, conditional, city?.state ?: civ.state))
                continue
            when (conditional.type) {
                UniqueType.ConditionalBuildingBuiltAmount -> {
                    val building = civ.getEquivalentBuilding(conditional.params[0]).name
                    val amount = conditional.params[1].toInt()
                    val cityFilter = conditional.params[2]
                    val numberOfCities = civ.cities.count {
                        it.cityConstructions.containsBuildingOrEquivalent(building) && it.matchesFilter(cityFilter)
                    }
                    if (numberOfCities < amount)
                    {
                        yield(RejectionReasonType.RequiresBuildingInSomeCities.toInstance(
                            "Requires a [$building] in at least [$amount] cities" +
                                " ($numberOfCities/$numberOfCities)"))
                    }
                }
                UniqueType.ConditionalBuildingBuiltAll -> {
                    val building = civ.getEquivalentBuilding(conditional.params[0]).name
                    val cityFilter = conditional.params[1]
                    if(civ.cities.any { it.matchesFilter(cityFilter)
                            !it.isPuppet && !it.cityConstructions.containsBuildingOrEquivalent(building)
                        }) {
                        yield(RejectionReasonType.RequiresBuildingInAllCities.toInstance(
                            "Requires a [${building}] in all cities"))
                    }
                }
                else -> {
                    if (built)
                        yield(RejectionReasonType.CanOnlyBeBuiltInSpecificCities.toInstance(unique.getDisplayText()))
                    else
                        yield(RejectionReasonType.ShouldNotBeDisplayed.toInstance())
                }
            }
        }
    }

    @Readonly
    private fun canSpawnBarbarianAtTile(unique: Unique, civ: Civilization, tile: Tile?): Sequence<RejectionReason> = sequence {
        for (conditional in unique.modifiers) {
            // We yield a rejection only when conditionals are NOT met
            if (Conditionals.conditionalApplies(unique, conditional, civ.state))
                continue
            when (conditional.type) {
                UniqueType.ConditionalInTiles -> {
                    if (tile?.matchesFilter(conditional.params[0], civ) == false)
                    {
                        yield(RejectionReasonType.CannotBeBuilt.toInstance(
                            "Cannot be built except in" + 
                                " (${conditional.params[0]})"))
                    }
                }
                UniqueType.ConditionalInTilesNot -> {
                    if (tile?.matchesFilter(conditional.params[0], civ) == true)
                    {
                        yield(RejectionReasonType.CannotBeBuilt.toInstance(
                            "Cannot be built in" +
                                " (${conditional.params[0]})"))
                    }
                }
                UniqueType.ConditionalNearTiles -> {
                    if (tile?.getTilesInDistance(conditional.params[0].toInt())?.any {
                            it.matchesFilter(conditional.params[1], civ)
                        } == false)
                    {
                        yield(RejectionReasonType.CannotBeBuilt.toInstance(
                            "Cannot be built except near" +
                                " (${conditional.params[0]}) (${conditional.params[1]})"))
                    }
                }
                UniqueType.ConditionalNotNearTiles -> {
                    if (tile?.getTilesInDistance(conditional.params[0].toInt())?.any {
                            it.matchesFilter(conditional.params[1], civ)
                        } == true)
                    {
                        yield(RejectionReasonType.CannotBeBuilt.toInstance(
                            "Cannot be built near" +
                                " (${conditional.params[0]}) (${conditional.params[1]})"))
                    }
                }


                UniqueType.ConditionalBeforeEra -> {
                    val era = civ.gameInfo.ruleset.eras[conditional.params[0]]
                    if (era == null) yield(RejectionReasonType.RequiresEra.toInstance())
                    if (civ.getEraNumber() >= era!!.eraNumber) yield(RejectionReasonType.RequiresEra.toInstance())
                }
                UniqueType.ConditionalDuringEra -> {
                    val era = civ.gameInfo.ruleset.eras[conditional.params[0]]
                    if (era == null) yield(RejectionReasonType.RequiresEra.toInstance())
                    if (civ.getEraNumber() != era!!.eraNumber) yield(RejectionReasonType.RequiresEra.toInstance())
                }
                UniqueType.ConditionalStartingFromEra -> {
                    val era = civ.gameInfo.ruleset.eras[conditional.params[0]] 
                    if (era == null) yield(RejectionReasonType.RequiresEra.toInstance())
                    if (civ.getEraNumber() < era!!.eraNumber) yield(RejectionReasonType.RequiresEra.toInstance())
                }
                else -> {
                        yield(RejectionReasonType.ShouldNotBeDisplayed.toInstance())
                    }
            }
        }
    }

    @Readonly fun isBuildable(civInfo: Civilization) = getRejectionReasons(civInfo).none()

    override fun isBuildable(cityConstructions: CityConstructions): Boolean =
            getRejectionReasons(cityConstructions).none()


    @Readonly fun canSpawnAsBarbarian(civInfo: Civilization, tile: Tile) = getRejectionReasonsForBarbarians(civInfo, tile).none()

    fun construct(cityConstructions: CityConstructions, boughtWith: Stat?): MapUnit? {
        val civInfo = cityConstructions.city.civ
        val unit = civInfo.units.addUnit(this, cityConstructions.city)
            ?: return null  // couldn't place the unit, so there's actually no unit =(

        //movement penalty
        if (boughtWith != null && !civInfo.gameInfo.gameParameters.godMode && !unit.hasUnique(UniqueType.CanMoveImmediatelyOnceBought))
            unit.currentMovement = 0f

        addConstructionBonuses(unit, cityConstructions)

        return unit
    }

    // This returns the name of the unit this tech upgrades this unit to,
    // or null if there is no automatic upgrade at that tech.
    @Readonly
    fun automaticallyUpgradedInProductionToUnitByTech(techName: String): String? {
        for (obsoleteTech: String in techsAtWhichAutoUpgradeInProduction())
            if (obsoleteTech == techName)
                return upgradesTo
        return null
    }

    fun addConstructionBonuses(unit: MapUnit, cityConstructions: CityConstructions) {
        val civInfo = cityConstructions.city.civ

        @Suppress("LocalVariableName")
        var XP = 0

        cityConstructions.city.forEachMatchingUnique(UniqueType.UnitStartingExperience) { unique ->
            if (unit.matchesFilter(unique.params[0]) && cityConstructions.city.matchesFilter(unique.params[2]))
                XP += unique.params[1].toInt()
        }
        unit.promotions.XP = XP

        cityConstructions.city.forEachMatchingUnique(UniqueType.UnitStartingPromotions) { unique ->
            if (!cityConstructions.city.matchesFilter(unique.params[1])) return@forEachMatchingUnique
            val filter = unique.params[0]
            val promotion = unique.params.last()

            val isRelevantPromotion = filter == "relevant"
                    && civInfo.gameInfo.ruleset.unitPromotions.values
                .any { it.name == promotion && (unit.type.name in it.unitTypes || (unit.secondaryType != null && unit.secondaryType!!.name in it.unitTypes))}

            if (isRelevantPromotion || unit.matchesFilter(filter)) {
                unit.promotions.addPromotion(promotion, isFree = true)
            }
        }
    }

    @Readonly
    fun getReplacedUnit(ruleset: Ruleset): BaseUnit {
        return if (replaces == null) this
        else ruleset.units[replaces!!]!!
    }


    @Cache private val cachedMatchesFilterResult = HashMap<String, Boolean>()

    /** Implements [UniqueParameterType.BaseUnitFilter][com.unciv.models.ruleset.unique.UniqueParameterType.BaseUnitFilter] */
    @Readonly
    fun matchesFilter(filter: String, state: GameContext? = null, multiFilter: Boolean = true): Boolean {
        return if (multiFilter) MultiFilter.multiFilter(filter, {
            cachedMatchesFilterResult.getOrPut(it) { matchesSingleFilter(it, state) } ||
                state != null && hasTagUnique(it, state) ||
                state == null && hasTagUnique(it)
        })
        else cachedMatchesFilterResult.getOrPut(filter) { matchesSingleFilter(filter, state) } ||
            state != null && hasTagUnique(filter, state) ||
            state == null && hasTagUnique(filter)
    }
    
    @Readonly
    fun matchesSingleFilter(filter: String, state: GameContext? = null): Boolean {
        // all cases are constants for performance
        return when (filter) {
            "all", "All" -> true
            "Melee" -> isMelee()
            "Ranged" -> isRanged()
            "Civilian" -> isCivilian()
            "Military" -> isMilitary
            "Land" -> isLandUnit
            "Water" -> isWaterUnit
            "Air" -> isAirUnit()
            "Amphibious" -> isAmphibiousUnit()
            "Airborne" -> isAirborneUnit()
            "non-air" -> !isAirUnit()

            "Nuclear Weapon" -> isNuclearWeapon()
            "Great Person" -> isGreatPerson
            "Religious" -> hasUnique(UniqueType.ReligiousUnit)

            else -> {
                if (filter == unitType) return true
                if (filter == secondaryUnitType) return true
                else if (filter == name) return true
                else if (filter == replaces) return true
                
                for (requiredTech: String in requiredTechs())
                    if (ruleset.technologies[requiredTech]?.matchesFilter(filter, state, false) == true) return true
                if (
                // Uniques using these kinds of filters should be deprecated and replaced with adjective-only parameters
                    filter.endsWith(" units")
                    // "military units" --> "Military", using invariant locale
                    && matchesFilter(filter.removeSuffix(" units").lowercase().replaceFirstChar { it.uppercaseChar() },
                        multiFilter = false)
                ) return true
                return false
            }
        }
    }

    /** Determine whether this is a City-founding unit - abstract, **without any game context**.
     *  Use other methods for MapUnits or when there is a better StateForConditionals available. */
    @Readonly fun isCityFounder() = hasUnique(UniqueType.FoundCity, GameContext.IgnoreConditionals)

    val isGreatPerson by lazy { getMatchingUniques(UniqueType.GreatPerson).any() }
    @Readonly fun isGreatPersonOfType(type: String) = getMatchingUniques(UniqueType.GreatPerson).any { it.params[0] == type }

    /** Has a MapUnit implementation that does not ignore conditionals, which should be usually used */
    @Readonly private fun isNuclearWeapon() = hasUnique(UniqueType.NuclearWeapon, GameContext.IgnoreConditionals)

    /** Returns resource requirements from both uniques and requiredResource field */
    override fun getResourceRequirementsPerTurn(state: GameContext?): Counter<String> {
        val resourceRequirements = Counter<String>()
        if (requiredResource != null) resourceRequirements[requiredResource!!] = requiredResourceAmount
        for (unique in getMatchingUniques(UniqueType.ConsumesResources, state ?: GameContext.EmptyState))
            resourceRequirements.add(unique.params[1], unique.params[0].toInt())
        return resourceRequirements
    }


    @Readonly fun isRanged() = range > 0
    @Readonly fun isMelee() = !isRanged() && defenseStrength > 0
    val isMilitary by lazy { isRanged() || isMelee() }
    @Readonly fun isCivilian() = !isMilitary

    val isLandUnit by lazy { type.isLandUnit() }
    val isWaterUnit by lazy { type.isWaterUnit() }
    @Readonly fun isAirUnit() = type.isAirUnit()
    @Readonly fun isAmphibiousUnit() = type.isAmphibiousUnit()
    @Readonly fun isAirborneUnit() = type.isAirborneUnit()


    @Readonly
    fun isProbablySiegeUnit() = getMatchingUniques(UniqueType.Strength, GameContext.IgnoreConditionals)
                .any { it.params[0].toInt() > 0 && it.hasModifier(UniqueType.ConditionalVsCity) } || 
        getMatchingUniques(UniqueType.AttackStrength, GameContext.IgnoreConditionals)
        .any { it.params[0].toInt() > 0 && it.hasModifier(UniqueType.ConditionalVsCity) }


    @Transient @Cache
    private var cachedForceEvaluation: Int = -1
    
    @Readonly
    fun getForceEvaluation(): Int {
        if (cachedForceEvaluation < 0) 
            cachedForceEvaluation = evaluateForce()
        return cachedForceEvaluation
    }

    @Readonly
    private fun evaluateForce(): Int {
        if (defenseStrength == 0 && attackStrength == 0) return 0

        var power = defenseStrength.toFloat().pow(1.5f)
        var rangedPower = attackStrength.toFloat().pow(1.45f)

        // Value ranged naval units less
        if (isWaterUnit && !isAmphibiousUnit()) {
            rangedPower /= 2
        }
        if (rangedPower > 0)
            power = rangedPower

        // Replicates the formula from civ V, which is a lower multiplier than probably intended, because math
        // They did fix it in BNW so it was completely bugged and always 1, again math
        power = (power * movement.toFloat().pow(0.3f))

        if (hasUnique(UniqueType.SelfDestructs))
            power /= 2
        if (isNuclearWeapon())
            power += 4000

        // Uniques
        val allUniques = rulesetUniqueObjects.asSequence() +
            promotions.asSequence()
                .mapNotNull { ruleset.unitPromotions[it] }
                .flatMap { it.uniqueObjects }
        
        // When we have multiple conditional strength bonuses, only the highest one counts
        // Otherwise we get massive overvaluation of units with many conflicting conditionals
        var highestConditionalPowerBonus = 1f

        for (unique in allUniques) {
            when (unique.type) {
                UniqueType.AttackStrength -> {
                    if (unique.params[0].toInt() <= 0) continue
                    highestConditionalPowerBonus = (unique.params[0].toInt() / 2f).toPercent()
                }
                UniqueType.DefenseStrength -> {
                    if (unique.params[0].toInt() <= 0) continue
                    highestConditionalPowerBonus = (unique.params[0].toInt() / 2f).toPercent()
                }
                UniqueType.Strength -> {
                    if (unique.params[0].toInt() <= 0) continue
                    
                    highestConditionalPowerBonus = (unique.params[0].toInt()).toPercent() // Static bonus
                }
                UniqueType.StrengthNearCapital ->
                    if (unique.params[0].toInt() > 0)
                        power *= (unique.params[0].toInt() / 4f).toPercent()  // Bonus decreasing with distance from capital - not worth much most of the map???

                UniqueType.MayParadrop // Paradrop - 25% bonus
                    -> power *= 1.25f
                UniqueType.MustSetUp // Must set up - 20 % penalty
                    -> power /= 1.20f
                // Extra attacks - 20% bonus per extra attack (if sufficient movement)
                UniqueType.AdditionalAttacks -> {
                    val additionalAttacks = unique.params[0].toInt()
                    val limit = if (isAirUnit()) Int.MAX_VALUE else movement - 1
                    power *= (20f * min(additionalAttacks, limit)).toPercent()
                }
                else -> {}
            }
        }
        power *= highestConditionalPowerBonus

        return power.toInt()
    }
}
