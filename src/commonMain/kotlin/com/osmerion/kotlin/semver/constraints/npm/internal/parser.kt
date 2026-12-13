/*
 * Copyright (c) 2022 Peter Csajtai
 * Copyright (c) 2023-2026 Leon Linhart
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
@file:OptIn(ExperimentalConstraintApi::class)
package com.osmerion.kotlin.semver.constraints.npm.internal

import com.osmerion.kotlin.semver.ConstraintFormatException
import com.osmerion.kotlin.semver.constraints.ExperimentalConstraintApi
import com.osmerion.kotlin.semver.constraints.VersionPredicate
import com.osmerion.kotlin.semver.constraints.npm.NpmConstraintFormat
import com.osmerion.kotlin.semver.internal.PreRelease

internal fun NpmConstraintFormat.parseRange(source: CharSequence): List<VersionPredicate> {
    var range = SemVerPatterns.HYPHEN_RANGE.replace(source) { m ->
        if (tryParseNpmVersionDescriptor(m.value) != null) {
            m.value
        } else {
            "${m.groupValues[1]} - ${m.groupValues[9]}"
        }
    }

    // `> 1.2.3` => `>1.2.3`
    range = SemVerPatterns.COMPARATOR_TRIM.replace(range) { m ->
        "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}"
    }

    // `~ 1.2.3` => `~1.2.3`
    range = SemVerPatterns.TILDE_TRIM.replace(range) { m -> "${m.groupValues[1]}~" }

    // `^ 1.2.3` => `^1.2.3`
    range = SemVerPatterns.CARET_TRIM.replace(range) { m -> "${m.groupValues[1]}^" }

    // `v 1.2.3` => `v1.2.3`
    range = SemVerPatterns.X_RANGE_LOOSE.replace(range) { m ->
        "${m.groupValues[1].replace(SemVerPatterns.WHITESPACE, "")}${m.groupValues[2]}"
    }

    return range.split(SemVerPatterns.RANGE_SEPARATOR).map { parsePredicate(it) }
}

private fun NpmConstraintFormat.parsePredicate(source: String): VersionPredicate {
    val comp = source.replace(SemVerPatterns.BUILD, "").trim()

    tryParseNpmVersionDescriptor(comp)?.let { return XVersionRange(format = this, descriptor = it) }
    parseHyphenRange(comp)?.let { return it }

    val op = comp.startsWithOperator()

    return when {
        op != null -> ComparatorPredicate(
            format = this,
            descriptor = parseNpmVersionDescriptor(comp.substring(op.toString().length)),
            op = op
        )
        isX(comp) -> AnyVersion(comp)
        comp.startsWith("^") -> parseCaret(comp)
        comp.startsWith("~") -> parseTilde(comp)
        else -> XVersionRange(format = this, descriptor = parseNpmVersionDescriptor(comp))
    }
}

private fun NpmConstraintFormat.parseTilde(comp: String): TildeVersionRange {
    val regex = if (isStrict) SemVerPatterns.TILDE else SemVerPatterns.TILDE_LOOSE
    val match = regex.matchEntire(comp) ?: throw ConstraintFormatException("Invalid tilde range: $comp")

    // Group 1 is the whole version, including any prefix.
    return TildeVersionRange(format = this, parseNpmVersionDescriptor(match.groupValues[1]))
}

private fun NpmConstraintFormat.parseCaret(comp: String): CaretVersionRange {
    val regex = if (isStrict) SemVerPatterns.CARET else SemVerPatterns.CARET_LOOSE
    val match = regex.matchEntire(comp) ?: throw ConstraintFormatException("Invalid caret range: $comp")

    // Group 1 is the prefix, group 2 is the version.
    return CaretVersionRange(parseNpmVersionDescriptor(match.groupValues[2]))
}

private fun NpmConstraintFormat.parseHyphenRange(source: CharSequence): VersionPredicate? {
    val regex = if (isStrict) SemVerPatterns.HYPHEN_RANGE else SemVerPatterns.HYPHEN_RANGE_LOOSE
    val groups = regex.matchEntire(source)?.groupValues ?: return null

    // Each side has: whole, prefix, version, major, minor, patch, pre-release, build.
    fun descriptor(offset: Int) = RegularNpmVersionDescriptor(
        groups[offset],
        groups[offset + 1],
        groups[offset + 2],
        groups[offset + 3].takeIf { it.isNotEmpty() }?.let { PreRelease(it) }
    )

    return HyphenVersionRange(
        format = this,
        lowerBound = descriptor(offset = 4),
        upperBound = descriptor(offset = 12)
    )
}

internal fun isX(id: String?): Boolean = id.isNullOrEmpty() || id == "*" || id.equals("x", ignoreCase = true)

/**
 * Regular expressions, based on the patterns used by node-semver.
 *
 * Fragments are `const val` strings rather than [Regex] instances because `Regex.toString()` is platform-specific
 * (on JS it yields `/pattern/flags`), so a [Regex] must never be interpolated into another pattern.
 */
internal object SemVerPatterns {

    private const val IDENTIFIER_CHAR = """[a-zA-Z0-9-]"""

    private const val NUMERIC = """0|[1-9]\d*"""
    private const val NUMERIC_LOOSE = """\d+"""
    private const val NON_NUMERIC = """\d*[a-zA-Z-]$IDENTIFIER_CHAR*"""

    // Non-numeric identifiers must come first in the alternation.
    private const val PRERELEASE_IDENTIFIER = """(?:$NON_NUMERIC|$NUMERIC)"""
    private const val PRERELEASE_IDENTIFIER_LOOSE = """(?:$NON_NUMERIC|$NUMERIC_LOOSE)"""

    private const val PRERELEASE = """(?:-($PRERELEASE_IDENTIFIER(?:\.$PRERELEASE_IDENTIFIER)*))"""
    private const val PRERELEASE_LOOSE = """(?:-?($PRERELEASE_IDENTIFIER_LOOSE(?:\.$PRERELEASE_IDENTIFIER_LOOSE)*))"""

    private const val BUILD_PLAIN = """(?:\+($IDENTIFIER_CHAR+(?:\.$IDENTIFIER_CHAR+)*))"""

    private const val MAIN_VERSION_LOOSE = """($NUMERIC_LOOSE)\.($NUMERIC_LOOSE)\.($NUMERIC_LOOSE)"""
    private const val LOOSE_PLAIN = """([v=\s]*)$MAIN_VERSION_LOOSE$PRERELEASE_LOOSE?$BUILD_PLAIN?"""

    private const val X_IDENTIFIER = """$NUMERIC|x|X|\*"""
    private const val X_IDENTIFIER_LOOSE = """$NUMERIC_LOOSE|x|X|\*"""

    private const val X_RANGE_PLAIN =
        """([v=\s]*)(($X_IDENTIFIER)(?:\.($X_IDENTIFIER)(?:\.($X_IDENTIFIER)(?:$PRERELEASE)?$BUILD_PLAIN?)?)?)"""
    private const val X_RANGE_PLAIN_LOOSE =
        """([v=\s]*)(($X_IDENTIFIER_LOOSE)(?:\.($X_IDENTIFIER_LOOSE)(?:\.($X_IDENTIFIER_LOOSE)(?:$PRERELEASE_LOOSE)?$BUILD_PLAIN?)?)?)"""

    private const val OPERATOR = """([<>]?=?)"""
    private const val TILDE_OPERATOR = """(?:~>?)"""
    private const val CARET_OPERATOR = """(?:\^)"""

    val BUILD = Regex(BUILD_PLAIN)
    val WHITESPACE = Regex("""\s+""")

    // Lookbehind requires ES2018.
    val RANGE_SEPARATOR = Regex("""(?<!-)\s+(?!-)""")

    val X_RANGE = Regex("""^$X_RANGE_PLAIN$""")
    val X_RANGE_LOOSE = Regex("""^$X_RANGE_PLAIN_LOOSE$""")

    val COMPARATOR_TRIM = Regex("""(\s*)$OPERATOR\s*($LOOSE_PLAIN|$X_RANGE_PLAIN)""")
    val TILDE_TRIM = Regex("""(\s*)$TILDE_OPERATOR\s+""")
    val CARET_TRIM = Regex("""(\s*)$CARET_OPERATOR\s+""")

    val TILDE = Regex("""^$TILDE_OPERATOR($X_RANGE_PLAIN)$""")
    val TILDE_LOOSE = Regex("""^$TILDE_OPERATOR($X_RANGE_PLAIN_LOOSE)$""")

    val CARET = Regex("""^$CARET_OPERATOR$X_RANGE_PLAIN$""")
    val CARET_LOOSE = Regex("""^$CARET_OPERATOR$X_RANGE_PLAIN_LOOSE$""")

    val HYPHEN_RANGE = Regex("""^\s*($X_RANGE_PLAIN)\s*-\s*($X_RANGE_PLAIN)\s*$""")
    val HYPHEN_RANGE_LOOSE = Regex("""^\s*($X_RANGE_PLAIN_LOOSE)\s*-\s*($X_RANGE_PLAIN_LOOSE)\s*$""")

    val STAR = Regex("""([<>])?=?\s*\*""")

}
