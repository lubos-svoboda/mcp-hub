package cz.lubos.mcphub.status

import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.target.EnvironmentAvailability.Companion.ALL_ENVIRONMENTS
import cz.lubos.mcphub.target.Profile
import cz.lubos.mcphub.target.Unavailability
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

// The parts of the status page that show and change which environments clients can use.

internal const val PROFILE_PATH = "/status/profile"

internal fun tagPills(tags: List<String>): String = tags.joinToString("") { """ <span class="pill tag">${escape(it)}</span>""" }

/** The profiles to choose from, each saying what it takes; nothing when none is configured. */
internal fun profileMenu(availability: EnvironmentAvailability, environmentCount: Int): String {
    if (availability.profiles.isEmpty()) {
        return ""
    }
    val selected = availability.selectedProfile
    val choices = listOf(profileChoice("", ALL_ENVIRONMENTS, "every environment", environmentCount, isSelected = selected == null)) +
        availability.profiles.map { profileChoice(it.name, it.name, taggedWith(it), it.environmentCount, isSelected = it == selected) }
    return """
        <details id="profile" class="multiselect" data-live>
          <summary class="button">Profile: <span class="choice">${escape(selected?.name ?: ALL_ENVIRONMENTS)}</span> $CHEVRON_DOWN_ICON</summary>
          <form class="panel" method="post" action="$PROFILE_PATH">${choices.joinToString("")}</form>
        </details>
    """.trimIndent()
}

private fun profileChoice(value: String, name: String, takes: String, environmentCount: Int, isSelected: Boolean): String =
    """<button type="submit" class="profile" name="profile" value="${escape(value)}"${if (isSelected) """ aria-current="true"""" else ""}>""" +
        """<span class="mark">${if (isSelected) CHECK_ICON else ""}</span><span class="name">${escape(name)}</span>""" +
        """<span class="takes">${escape(takes)}</span><span class="count">$environmentCount</span></button>"""

internal fun availabilityNotice(notice: String?): String =
    notice?.let { """<div class="banner">${escape(it)}</div>""" } ?: ""

/** Switches an available environment off. */
internal fun switchOffButton(environmentName: String): String =
    switchButton(environmentName, "/status/switch-off/", isOn = true, title = "Switch off for every client")

/** Shows every environment, or only those clients can use, or only the others. */
internal const val ENVIRONMENT_STATE_SWITCH =
    """<div class="switch" role="radiogroup" aria-label="Environments to show">""" +
        """<label><input type="radio" name="environment-state" value="" checked>All</label>""" +
        """<label><input type="radio" name="environment-state" value="enabled">Enabled</label>""" +
        """<label><input type="radio" name="environment-state" value="disabled">Disabled</label></div>"""

/**
 * An environment clients cannot use keeps its place among the others. It is not checked, so the reason stands
 * where its state would, and it has a switch only when that would change anything.
 */
internal fun unavailableRow(order: Int, view: UnavailableEnvironmentView): String {
    val switch = if (view.unavailability == Unavailability.SwitchedOff) {
        switchButton(view.name, "/status/switch-on/", isOn = false, title = "Switch on for every client")
    } else {
        ""
    }
    return """
        <tr class="environment unavailable" data-order="$order" data-name="${escape(view.name)}" data-state="DISABLED" data-since="" data-search="${searchableText(view.name, view.description, view.tags)}">
          <td><span class="environment">${escape(view.name)}</span>${tagPills(view.tags)}<div class="description">${escape(view.description)}</div></td>
          <td class="state">${escape(reason(view.unavailability))}</td>
          <td class="since"></td>
          <td class="access"></td>
          <td class="availability">$switch</td>
          <td class="go"></td>
        </tr>
    """.trimIndent()
}

private fun reason(unavailability: Unavailability): String = when (unavailability) {
    Unavailability.DisabledInConfiguration -> "disabled in the configuration"
    is Unavailability.OutsideProfile -> "not in profile ${unavailability.profileName}"
    Unavailability.SwitchedOff -> "switched off"
}

private fun switchButton(environmentName: String, path: String, isOn: Boolean, title: String): String =
    """<form method="post" action="$path${URLEncoder.encode(environmentName, StandardCharsets.UTF_8)}">""" +
        """<button type="submit" class="toggle" role="switch" aria-checked="$isOn" aria-label="${escape(environmentName)}" title="$title"></button></form>"""

/** What the filter of the page looks through. */
internal fun searchableText(name: String, description: String, tags: List<String>): String =
    escape((listOf(name, description) + tags).joinToString(" ").lowercase())

internal fun environmentCount(count: Int, unavailable: Int): String =
    "$count environment${if (count == 1) "" else "s"}" + if (unavailable == 0) "" else ", $unavailable disabled"

/** As in "tagged dev, test or home". */
private fun taggedWith(profile: Profile): String {
    val allButLast = profile.tags.dropLast(1)
    val last = profile.tags.last()
    return "tagged " + if (allButLast.isEmpty()) last else "${allButLast.joinToString()} or $last"
}
