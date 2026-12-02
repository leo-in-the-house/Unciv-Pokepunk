package com.unciv.models.ruleset

import com.unciv.Constants
import com.unciv.logic.MultiFilter
import com.unciv.UncivGame
import com.unciv.models.ruleset.unique.GameContext
import com.unciv.models.ruleset.tile.TileImprovement
import com.unciv.models.ruleset.unit.BaseUnit
import com.unciv.models.ruleset.unique.UniqueType
import com.unciv.models.ruleset.unique.UniqueTarget
import com.unciv.models.translations.tr
import com.unciv.ui.objectdescriptions.FormattedLineListBuilder
import com.unciv.ui.objectdescriptions.FormattedLineListBuilder.Companion.buildCivilopediaText
import com.unciv.ui.screens.civilopediascreen.FormattedLine
import yairm210.purity.annotations.Readonly

class Belief() : RulesetObject() {
    var type: BeliefType = BeliefType.None

    constructor(type: BeliefType) : this() {
        this.type = type
    }

    override fun getUniqueTarget() =
        if (type.isFounder)  UniqueTarget.FounderBelief
        else UniqueTarget.FollowerBelief

    @Readonly
    fun matchesFilter(filter: String, state: GameContext? = null, multiFilter: Boolean = true): Boolean {
        return if (multiFilter) MultiFilter.multiFilter(filter, {
            matchesSingleFilter(it, state) ||
                state != null && hasTagUnique(it, state) ||
                state == null && hasTagUnique(it)
        })
        else matchesSingleFilter(filter, state) ||
            state != null && hasTagUnique(filter, state) ||
            state == null && hasTagUnique(filter)
    }

    @Readonly
    fun matchesSingleFilter(filter: String, state: GameContext? = null): Boolean {
        return when (filter) {
            name -> true
            in Constants.all -> true
            type.name -> true // Belief type
            else -> false
        }
    }

    override fun makeLink() = "Belief/$name"
    override fun getCivilopediaTextHeader() = FormattedLine(name, icon = makeLink(), header = 2, color = if (type == BeliefType.None) "#e34a2b" else "")
    override fun getSortGroup(ruleset: Ruleset) = type.ordinal
    override fun getSubCategory(ruleset: Ruleset) = type.getSubCategory()

    override fun getCivilopediaTextLines(ruleset: Ruleset): List<FormattedLine> {
        return getCivilopediaTextLines(false, ruleset)
    }

    // This special overload is called from Religion overview and Religion picker
    fun getCivilopediaTextLines(withHeader: Boolean, ruleset: Ruleset) = buildCivilopediaText {
        if (withHeader) {
            add(name, size = Constants.headingFontSize, centered = true, link = makeLink())
            space()
        }
        if (type != BeliefType.None)
            add("{Type}: {$type}", color = type.color, centered = withHeader)
        addUniques(FormattedLineListBuilder.SeparatorType.None)
        val (enabledBuildings, enabledUnits, enabledImprovements) = getEnabledObjects(ruleset)
        if (enabledBuildings.isNotEmpty() || enabledUnits.isNotEmpty() || enabledImprovements.isNotEmpty()) {
            space()
            if (enabledBuildings.isNotEmpty()) {
                add("Buildings enabled:", header = 3)
                for (building in enabledBuildings)
                    add(" • ${building.name.tr()} (${building.getShortDescription()})",
                        link = building.makeLink(), indent = 1)
            }
            if (enabledUnits.isNotEmpty()) {
                add("Units enabled:", header = 3)
                for (unit in enabledUnits)
                    add(" • ${unit.name.tr()} (${unit.getShortDescription()})",
                        link = unit.makeLink(), indent = 1)
            }
            if (enabledImprovements.isNotEmpty()) {
                add("Improvements enabled:", header = 3)
                for (improvement in enabledImprovements)
                    add(" • ${improvement.name.tr()}", link = improvement.makeLink(), indent = 1)
            }
        }
    }

    /** Returns the Buildings / Units / Tile Improvements that this belief unlocks, for display in the Religion screen. */
    @Readonly
    fun getEnabledObjects(ruleset: Ruleset): Triple<List<Building>, List<BaseUnit>, List<TileImprovement>> =
        Triple(
            ruleset.buildings.values.filter { isEnabledByBelief(it) }.toList(),
            ruleset.units.values.filter { isEnabledByBelief(it) }.toList(),
            ruleset.tileImprovements.values.filter { isEnabledByBelief(it) }.toList()
        )

    /** Used in ReligionOverviewTab to display which Buildings/Units/Improvements this belief unlocks. */
    fun getDescription(ruleset: Ruleset): String {
        val (enabledBuildings, enabledUnits, enabledImprovements) = getEnabledObjects(ruleset)
        val lineList = mutableListOf<String>()
        if (enabledBuildings.isNotEmpty()) {
            lineList += "Buildings enabled: \n"
            for (building in enabledBuildings)
                lineList += " • ${building.name.tr()} (${building.getShortDescription()})\n"
        }
        if (enabledUnits.isNotEmpty()) {
            lineList += "Units enabled: \n"
            for (unit in enabledUnits)
                lineList += " • ${unit.name.tr()} (${unit.getShortDescription()})\n"
        }
        if (enabledImprovements.isNotEmpty()) {
            lineList += "Improvements enabled: \n"
            for (improvement in enabledImprovements)
                lineList += " • ${improvement.name.tr()} "
        }
        return lineList.joinToString("")
    }

    @Readonly
    private fun isEnabledByBelief(rulesetObject: IRulesetObject) =
        rulesetObject.getMatchingUniques(UniqueType.OnlyAvailable, GameContext.IgnoreConditionals).any {
            it.getModifiers(UniqueType.ConditionalAfterPolicyOrBelief).any { it.params[0] == name }
        }
            || rulesetObject.getMatchingUniques(UniqueType.Unavailable).any {
            it.getModifiers(UniqueType.ConditionalBeforePolicyOrBelief).any { it.params[0] == name }
        }

    companion object {
        @Readonly
        fun getBeliefsMatching(name: String, ruleset: Ruleset) =
            ruleset.beliefs.values.asSequence()
            .filterNot { it.isHiddenFromCivilopedia(ruleset) }
            .filter { it.hasUniquesMentioning(name) }

        /** Get CivilopediaText lines for all Beliefs referencing a given name in an unique parameter,
         *  With optional spacing and "See Also:" header.
         *
         *  The gradual builder pattern conversion will need to replace this with [getBeliefsMatching], appending to any other see-also objects,
         *  then format the list themselves. In a later stage, that formatting will get a helper in the builder.
         */
        @Deprecated("TODO - see Kdoc")
        fun getCivilopediaTextMatching(
            name: String,
            ruleset: Ruleset,
            withSeeAlso: Boolean = true
        ): Sequence<FormattedLine> = sequence {
            val matchingBeliefs = getBeliefsMatching(name, ruleset)
            if (matchingBeliefs.none()) return@sequence
            if (withSeeAlso) { yield(FormattedLine()); yield(FormattedLine("{See also}:")) }
            yieldAll(matchingBeliefs.map { FormattedLine(it.name, link = it.makeLink(), indent = 1) })
        }

        fun getCivilopediaBeliefsEntry(ruleset: Ruleset) = Belief().apply {
            name = "Beliefs"
            civilopediaText = buildCivilopediaText {
                add("There are four types of beliefs: Pantheon, Founder, Follower and Enhancer beliefs.")
                add("Pantheon and Follower beliefs apply to each city following your religion, while Founder and Enhancer beliefs only apply to the founder of a religion.")
            }
        }

        fun getCivilopediaReligionEntry(ruleset: Ruleset) = Belief().apply {
            name = "Religions"
            civilopediaText = buildCivilopediaText {
                ruleset.religions.sortedWith(compareBy(UncivGame.Current.settings.getCollatorFromLocale()) { it.tr(hideIcons = true) }).forEach {
                    add(it, icon = "Belief/$it")
                }
            }
        }
    }
}

/** Subtypes of Beliefs - directly deserialized.
 *  @param isFollower - Behaves as "follower" belief, Uniques processed per city
 *  @param isFounder - Behaves as "founder" belief, Uniques processed globally for founding civ only
 * */
enum class BeliefType(val color: String, val isFollower: Boolean = false, val isFounder: Boolean = false) {
    None("") {
        override fun getSubCategory() = null
    },
    Pantheon("#44c6cc", isFounder = true),
    Original("#c00000", isFollower = true),
    Collab("#ccaa44", isFollower = true),
    Subculture("#72cc45", isFounder = true),
    Publisher("#2020ff", isFounder = true),
    Any("") {
        override fun getSubCategory() = null
    },
    ;
    internal open fun getSubCategory(): String? = name
}
