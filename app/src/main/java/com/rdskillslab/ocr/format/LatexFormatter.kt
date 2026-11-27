package com.rdskillslab.ocr.format

enum class MathRunStyle {
    NORMAL,
    SUPERSCRIPT,
    SUBSCRIPT,
    FRAC_NUM,
    FRAC_DEN,
}

data class MathRun(
    val text: String,
    val style: MathRunStyle = MathRunStyle.NORMAL,
)

object LatexFormatter {
    private val SYMBOLS = mapOf(
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ",
        "\\epsilon" to "ε", "\\varepsilon" to "ε", "\\zeta" to "ζ", "\\eta" to "η",
        "\\theta" to "θ", "\\vartheta" to "ϑ", "\\iota" to "ι", "\\kappa" to "κ",
        "\\lambda" to "λ", "\\mu" to "μ", "\\nu" to "ν", "\\xi" to "ξ",
        "\\pi" to "π", "\\varpi" to "ϖ", "\\rho" to "ρ", "\\sigma" to "σ",
        "\\tau" to "τ", "\\upsilon" to "υ", "\\phi" to "φ", "\\varphi" to "ϕ",
        "\\chi" to "χ", "\\psi" to "ψ", "\\omega" to "ω",
        "\\Gamma" to "Γ", "\\Delta" to "Δ", "\\Theta" to "Θ", "\\Lambda" to "Λ",
        "\\Xi" to "Ξ", "\\Pi" to "Π", "\\Sigma" to "Σ", "\\Upsilon" to "Υ",
        "\\Phi" to "Φ", "\\Psi" to "Ψ", "\\Omega" to "Ω",
        "\\leq" to "≤", "\\le" to "≤", "\\geq" to "≥", "\\ge" to "≥",
        "\\neq" to "≠", "\\ne" to "≠", "\\approx" to "≈", "\\equiv" to "≡",
        "\\sim" to "∼", "\\simeq" to "≃", "\\cong" to "≅", "\\propto" to "∝",
        "\\pm" to "±", "\\mp" to "∓", "\\times" to "×", "\\div" to "÷",
        "\\cdot" to "·", "\\ast" to "∗", "\\star" to "⋆", "\\circ" to "∘",
        "\\bullet" to "•", "\\oplus" to "⊕", "\\otimes" to "⊗",
        "\\sum" to "∑", "\\prod" to "∏", "\\coprod" to "∐",
        "\\int" to "∫", "\\iint" to "∬", "\\iiint" to "∭", "\\oint" to "∮",
        "\\partial" to "∂", "\\nabla" to "∇", "\\infty" to "∞",
        "\\forall" to "∀", "\\exists" to "∃", "\\nexists" to "∄",
        "\\in" to "∈", "\\notin" to "∉", "\\ni" to "∋",
        "\\subset" to "⊂", "\\subseteq" to "⊆", "\\supset" to "⊃", "\\supseteq" to "⊇",
        "\\cup" to "∪", "\\cap" to "∩", "\\setminus" to "∖", "\\emptyset" to "∅",
        "\\varnothing" to "∅", "\\land" to "∧", "\\lor" to "∨", "\\lnot" to "¬", "\\neg" to "¬",
        "\\to" to "→", "\\rightarrow" to "→", "\\leftarrow" to "←", "\\leftrightarrow" to "↔",
        "\\Rightarrow" to "⇒", "\\implies" to "⇒", "\\Leftarrow" to "⇐",
        "\\Leftrightarrow" to "⇔", "\\iff" to "⇔", "\\mapsto" to "↦",
        "\\uparrow" to "↑", "\\downarrow" to "↓",
        "\\langle" to "⟨", "\\rangle" to "⟩", "\\lceil" to "⌈", "\\rceil" to "⌉",
        "\\lfloor" to "⌊", "\\rfloor" to "⌋", "\\mid" to "∣", "\\|" to "‖",
        "\\dots" to "…", "\\ldots" to "…", "\\cdots" to "⋯", "\\vdots" to "⋮",
        "\\ddots" to "⋱", "\\degree" to "°", "\\circ" to "∘",
        "\\mathbb{R}" to "ℝ", "\\mathbb{N}" to "ℕ", "\\mathbb{Z}" to "ℤ",
        "\\mathbb{Q}" to "ℚ", "\\mathbb{C}" to "ℂ",
        "\\%" to "%", "\\$" to "$", "\\&" to "&", "\\_" to "_",
        "\\{" to "{", "\\}" to "}", "\\," to " ", "\\;" to " ", "\\:" to " ",
        "\\quad" to "  ", "\\qquad" to "    ", "\\!" to "",
    )

    private val FUNCTIONS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc",
        "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
        "log", "ln", "exp", "lim", "sup", "inf", "max", "min", "arg", "det", "dim", "ker", "deg", "gcd", "mod",
    )

    private val WRAPPER_COMMANDS = setOf(
        "text", "mathrm", "mathbf", "mathit", "mathsf", "mathtt", "mathcal",
        "operatorname", "boldsymbol", "vec", "hat", "bar", "tilde", "overline", "underline",
    )

    fun format(rawLatex: String): List<MathRun> {
        val cleaned = normalizeSpacing(rawLatex.trim())
        val out = ArrayList<MathRun>()
        parseRange(cleaned, 0, cleaned.length, MathRunStyle.NORMAL, out)
        return mergeRuns(out)
    }

    fun toPlainUnicode(rawLatex: String): String =
        format(rawLatex).joinToString("") { run ->
            when (run.style) {
                MathRunStyle.SUPERSCRIPT -> toUnicodeSuper(run.text)
                MathRunStyle.SUBSCRIPT -> toUnicodeSub(run.text)
                else -> run.text
            }
        }

    private fun normalizeSpacing(s: String): String {
        // Indra MathRec emits space-separated tokens like "x _ { i } \leq 1"
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun parseRange(
        s: String,
        start: Int,
        end: Int,
        style: MathRunStyle,
        out: MutableList<MathRun>,
    ) {
        var i = start
        while (i < end) {
            val ch = s[i]
            when {
                ch == ' ' -> {
                    // Only preserve spaces separating tokens within the same run style (skip leading spaces inside { ... } / ^ / _)
                    val last = out.lastOrNull()
                    val prev = if (last != null && last.style == style) last.text.lastOrNull() else null
                    val next = nextNonSpace(s, i + 1, end)
                    if (prev != null && next != null && needsSpace(prev, next)) {
                        out.add(MathRun(" ", style))
                    }
                    i++
                }
                ch == '^' || ch == '_' -> {
                    val targetStyle = if (ch == '^') MathRunStyle.SUPERSCRIPT else MathRunStyle.SUBSCRIPT
                    i++
                    while (i < end && s[i] == ' ') i++
                    if (i < end) {
                        val (argStart, argEnd, nextIdx) = readArg(s, i, end)
                        parseRange(s, argStart, argEnd, targetStyle, out)
                        i = nextIdx
                    }
                }
                ch == '{' -> {
                    val close = findMatchingBrace(s, i, end)
                    parseRange(s, i + 1, close, style, out)
                    i = if (close < end) close + 1 else end
                }
                ch == '\\' -> {
                    val cmdEnd = readCommandEnd(s, i, end)
                    val cmd = s.substring(i, cmdEnd)
                    when {
                        cmd == "\\frac" || cmd == "\\dfrac" || cmd == "\\tfrac" -> {
                            var cur = skipSpaces(s, cmdEnd, end)
                            val (nStart, nEnd, afterN) = readArg(s, cur, end)
                            cur = skipSpaces(s, afterN, end)
                            val (dStart, dEnd, afterD) = readArg(s, cur, end)
                            val numRuns = ArrayList<MathRun>()
                            parseRange(s, nStart, nEnd, style, numRuns)
                            val denRuns = ArrayList<MathRun>()
                            parseRange(s, dStart, dEnd, style, denRuns)
                            val numStr = numRuns.joinToString("") { it.text }.trim()
                            val denStr = denRuns.joinToString("") { it.text }.trim()
                            val wrapNum = numStr.any { it in "+- " } && !numStr.startsWith("(")
                            val wrapDen = denStr.any { it in "+- " } && !denStr.startsWith("(")
                            if (wrapNum) out.add(MathRun("(", style))
                            out.addAll(numRuns)
                            if (wrapNum) out.add(MathRun(")", style))
                            out.add(MathRun("/", style))
                            if (wrapDen) out.add(MathRun("(", style))
                            out.addAll(denRuns)
                            if (wrapDen) out.add(MathRun(")", style))
                            i = afterD
                        }
                        cmd == "\\sqrt" -> {
                            var cur = skipSpaces(s, cmdEnd, end)
                            if (cur < end && s[cur] == '[') {
                                val closeBr = s.indexOf(']', cur + 1).let { if (it in 0 until end) it else end }
                                val rootIdx = s.substring(cur + 1, closeBr).trim()
                                out.add(MathRun(rootIdx, MathRunStyle.SUPERSCRIPT))
                                cur = skipSpaces(s, (closeBr + 1).coerceAtMost(end), end)
                            }
                            val (aStart, aEnd, afterA) = readArg(s, cur, end)
                            val inner = ArrayList<MathRun>()
                            parseRange(s, aStart, aEnd, style, inner)
                            val single = inner.sumOf { it.text.length } <= 1
                            out.add(MathRun(if (single) "√" else "√(", style))
                            out.addAll(inner)
                            if (!single) out.add(MathRun(")", style))
                            i = afterA
                        }
                        cmd == "\\mathbb" -> {
                            val cur = skipSpaces(s, cmdEnd, end)
                            val (aStart, aEnd, afterA) = readArg(s, cur, end)
                            val key = "\\mathbb{${s.substring(aStart, aEnd).trim()}}"
                            out.add(MathRun(SYMBOLS[key] ?: s.substring(aStart, aEnd).trim(), style))
                            i = afterA
                        }
                        cmd.removePrefix("\\") in WRAPPER_COMMANDS -> {
                            val cur = skipSpaces(s, cmdEnd, end)
                            val (aStart, aEnd, afterA) = readArg(s, cur, end)
                            val innerText = s.substring(aStart, aEnd).replace(" ", "")
                            out.add(MathRun(innerText, style))
                            i = afterA
                        }
                        cmd == "\\left" || cmd == "\\right" -> {
                            i = cmdEnd
                        }
                        cmd == "\\begin" || cmd == "\\end" -> {
                            val cur = skipSpaces(s, cmdEnd, end)
                            val (_, _, afterA) = readArg(s, cur, end)
                            i = afterA
                        }
                        cmd == "\\\\" -> {
                            out.add(MathRun("\n", style))
                            i = cmdEnd
                        }
                        SYMBOLS.containsKey(cmd) -> {
                            val sym = SYMBOLS[cmd]!!
                            val padded = if (cmd in setOf("\\leq", "\\le", "\\geq", "\\ge", "\\neq", "\\ne", "\\approx", "\\equiv", "\\in", "\\notin", "\\subset", "\\subseteq", "\\cup", "\\cap", "\\to", "\\rightarrow", "\\leftarrow", "\\leftrightarrow", "\\Rightarrow", "\\implies", "\\Leftrightarrow", "\\iff", "\\mapsto")) {
                                " $sym "
                            } else sym
                            out.add(MathRun(padded, style))
                            i = cmdEnd
                        }
                        cmd.removePrefix("\\") in FUNCTIONS -> {
                            out.add(MathRun(cmd.removePrefix("\\") + " ", style))
                            i = cmdEnd
                        }
                        else -> {
                            out.add(MathRun(cmd.removePrefix("\\"), style))
                            i = cmdEnd
                        }
                    }
                }
                ch in setOf('=', '+', '<', '>') -> {
                    out.add(MathRun(" $ch ", style))
                    i++
                }
                else -> {
                    out.add(MathRun(ch.toString(), style))
                    i++
                }
            }
        }
    }

    private fun readCommandEnd(s: String, start: Int, end: Int): Int {
        if (start + 1 >= end) return end
        if (!s[start + 1].isLetter()) return start + 2
        var idx = start + 1
        while (idx < end && s[idx].isLetter()) idx++
        return idx
    }

    private fun skipSpaces(s: String, start: Int, end: Int): Int {
        var i = start
        while (i < end && s[i] == ' ') i++
        return i
    }

    private fun nextNonSpace(s: String, start: Int, end: Int): Char? {
        var i = start
        while (i < end && s[i] == ' ') i++
        return if (i < end) s[i] else null
    }

    private fun needsSpace(prev: Char, next: Char): Boolean {
        if (prev == ' ' || prev == '\n' || prev == '(' || prev == '[' || prev == '√') return false
        if (next == ')' || next == ']' || next == ',' || next == '.' || next == ';' || next == ':') return false
        if (prev.isLetterOrDigit() && next.isLetterOrDigit()) return true
        return false
    }

    private fun readArg(s: String, start: Int, end: Int): Triple<Int, Int, Int> {
        if (start >= end) return Triple(start, start, start)
        if (s[start] == '{') {
            val close = findMatchingBrace(s, start, end)
            var aStart = start + 1
            var aEnd = close
            while (aStart < aEnd && s[aStart] == ' ') aStart++
            while (aEnd > aStart && s[aEnd - 1] == ' ') aEnd--
            return Triple(aStart, aEnd, if (close < end) close + 1 else end)
        }
        if (s[start] == '\\') {
            val cmdEnd = readCommandEnd(s, start, end)
            return Triple(start, cmdEnd, cmdEnd)
        }
        return Triple(start, start + 1, start + 1)
    }

    private fun findMatchingBrace(s: String, openIdx: Int, end: Int): Int {
        var depth = 0
        var i = openIdx
        while (i < end) {
            when (s[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return end
    }

    private fun mergeRuns(runs: List<MathRun>): List<MathRun> {
        if (runs.isEmpty()) return emptyList()
        val out = ArrayList<MathRun>()
        for (r in runs) {
            if (r.text.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && last.style == r.style) {
                out[out.lastIndex] = last.copy(text = (last.text + r.text).replace(Regex(" {2,}"), " "))
            } else {
                out.add(r.copy(text = r.text.replace(Regex(" {2,}"), " ")))
            }
        }
        return out
    }

    private val SUPER_MAP = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ',
    )

    private val SUB_MAP = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
        's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
    )

    private fun toUnicodeSuper(text: String): String {
        val t = text.trim()
        return if (t.all { it in SUPER_MAP }) t.map { SUPER_MAP[it]!! }.joinToString("") else "^($t)"
    }

    private fun toUnicodeSub(text: String): String {
        val t = text.trim()
        return if (t.all { it in SUB_MAP }) t.map { SUB_MAP[it]!! }.joinToString("") else "_($t)"
    }
}
