// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal.keyboard_parser

import android.content.Context
import android.content.res.Configuration
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Key.KeyParams
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyData
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyLabel
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyType
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.SimplePopups
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.TextKeyData
import helium314.keyboard.latin.common.isEmoji
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.LayoutType
import helium314.keyboard.latin.utils.POPUP_KEYS_LAYOUT
import helium314.keyboard.latin.utils.POPUP_KEYS_NUMBER
import helium314.keyboard.latin.utils.replaceFirst
import helium314.keyboard.latin.utils.splitAt
import helium314.keyboard.latin.utils.sumOf
import kotlin.math.roundToInt

/**
 * Abstract parser class that handles creation of keyboard from [KeyData] arranged in rows,
 * provided by the extending class.
 *
 * Functional keys are pre-defined and can't be changed, with exception of comma, period and similar
 * keys in symbol layouts.
 * By default, all normal keys have the same width and flags, which may cause issues with the
 * requirements of certain non-latin languages.
 */
class KeyboardParser(private val params: KeyboardParams, private val context: Context) {
    private val defaultLabelFlags = when {
        params.mId.isAlphabetKeyboard -> params.mLocaleKeyboardInfos.labelFlags
        // reproduce the no-hints in symbol layouts
        // todo: add setting? or put it in TextKeyData to happen only if no label flags specified explicitly?
        params.mId.isAlphaOrSymbolKeyboard -> Key.LABEL_FLAGS_DISABLE_HINT_LABEL
        else -> 0
    }

    fun parseLayout(): ArrayList<ArrayList<KeyParams>> {
        params.readAttributes(context, null)

        // todo: maybe determine layoutType earlier, and to less stuff based on elementId
        val layoutType = when (params.mId.mElementId) {
            KeyboardId.ELEMENT_SYMBOLS -> LayoutType.SYMBOLS
            KeyboardId.ELEMENT_SYMBOLS_SHIFTED -> LayoutType.MORE_SYMBOLS
            KeyboardId.ELEMENT_PHONE -> LayoutType.PHONE
            KeyboardId.ELEMENT_PHONE_SYMBOLS -> LayoutType.PHONE_SYMBOLS
            KeyboardId.ELEMENT_NUMBER -> LayoutType.NUMBER
            KeyboardId.ELEMENT_NUMPAD -> if (Settings.getValues().mDisplayOrientation == Configuration.ORIENTATION_LANDSCAPE)
                LayoutType.NUMPAD_LANDSCAPE else LayoutType.NUMPAD
            KeyboardId.ELEMENT_EMOJI_BOTTOM_ROW -> LayoutType.EMOJI_BOTTOM
            KeyboardId.ELEMENT_CLIPBOARD_BOTTOM_ROW -> LayoutType.CLIPBOARD_BOTTOM
            else -> LayoutType.MAIN
        }
        val baseKeys = LayoutParser.parseLayout(layoutType, params, context)
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val symbols = params.mId.isAlphaOrSymbolKeyboard && !params.mId.isAlphabetKeyboard
        val dashboardSymbols = symbols && baseKeys.size in 3..4 && baseKeys[0].size <= 10 &&
            baseKeys[1].size <= 10 && baseKeys[2].size <= 7 && (baseKeys.getOrNull(3)?.size ?: 0) <= 4
        val keysInRows = if (landscape && (params.mId.isAlphabetKeyboard && baseKeys.size == 3 || dashboardSymbols))
            dashboardRows(baseKeys)
        else createRows(baseKeys).also { rows ->
            // Keep the three digit columns fixed. Hide shares the first row with minus,
            // leaving two cells each for space, delete and the editor action.
            if (layoutType == LayoutType.NUMBER && rows.size == 4 && rows.all { it.size == 4 }
                && rows[0].last().mCode == '-'.code && rows[1].last().mCode == ' '.code
                && rows[2].last().mCode == KeyCode.DELETE && rows[3].last().mCode == '\n'.code) {
                rows.first().add(TextKeyData(label = "\u2304", code = KeyCode.IME_HIDE_UI).toKeyParams(params))
                rows.forEach { row -> row.forEach { it.mWidth = 1f } }
                for (i in 1..3) rows[i].last().mWidth = 2f
            } else if (rows.isNotEmpty()) {
                val last = rows.last()
                last.forEach { it.mWidth *= .925f }
                last.add(TextKeyData(label = "\u2304", code = KeyCode.IME_HIDE_UI, width = .075f).toKeyParams(params))
            }
        }
        val heightRescale: Float
        if (params.mId.isEmojiClipBottomRow) {
            heightRescale = 4f
            // to have same height as alpha keyboard we act as if we had the default number of rows
            val virtualRows = if (Settings.getValues().mShowsNumberRow) 5 else 4
            // params rescale is not perfect, especially mTopPadding may cause 1 pixel offsets because it's already been converted to int once
            params.mOccupiedHeight /= virtualRows
            params.mBaseHeight /= virtualRows
            params.mTopPadding = (params.mTopPadding.toDouble() / virtualRows).roundToInt()
        } else {
            // rescale height if we have anything but the usual 4 rows
            heightRescale = if (keysInRows.size != 4) 4f / keysInRows.size else 1f
        }
        if (heightRescale != 1f) {
            keysInRows.forEach { row -> row.forEach { it.mHeight *= heightRescale } }
        }
        if (params.mId.isAlphaOrSymbolKeyboard || params.mId.isNumberLayout) {
            fitKeyGrid(keysInRows)
            return keysInRows
        }
        return keysInRows
    }

    private fun fitKeyGrid(rows: ArrayList<ArrayList<KeyParams>>) {
        if (rows.isEmpty() || rows.any { it.isEmpty() }) return
        fun flexible(k: KeyParams) = k.mBackgroundType == Key.BACKGROUND_TYPE_ACTION ||
            k.mCode == KeyCode.DELETE || k.mCode == KeyCode.SHIFT || k.mCode == 32 ||
            k.mCode == 10 || Character.digit(k.mCode, 10) == 0

        val compact = rows.flatten().filter { !it.isSpacer && !flexible(it) && it.mWidth > 0 }
            .map { it.mWidth }.sorted()
        if (compact.isEmpty()) return
        val unit = compact[compact.size / 2]
        // Keep layout-defined stagger and the proportions of the spacebar and action keys.
        for (row in rows) for (key in row) {
            key.mWidth = when {
                key.isSpacer -> key.mWidth / unit
                flexible(key) -> (key.mWidth / unit).coerceAtLeast(1f)
                else -> 1f
            }
        }
        val columns = rows.maxOf { row -> row.sumOf { it.mWidth } }
        val dm = context.resources.displayMetrics
        // Perspective-corrected reference: gaps occupy 11% of a column and
        // 12% of a row pitch. The outer inset is about twice the ordinary gap.
        val reference = params.alphabetGrid
        val widthPitch = params.mOccupiedWidth / (columns + .40f - .11f)
        val pitch = if (reference == null) minOf(widthPitch,
            dm.heightPixels * .58f / (rows.size * 1.01f + .40f - .12f))
        else minOf(widthPitch, reference.mMostCommonKeyHeight / 1.01f,
            reference.mBaseHeight / (rows.size * 1.01f))
        val gap = (pitch * .11f).roundToInt().coerceAtLeast(1)
        val rowGap = (pitch * .12f).roundToInt().coerceAtLeast(1)
        val inset = (pitch * .20f).roundToInt()
        val gridWidth = (columns * pitch).roundToInt()
        params.mLeftPadding = (params.mOccupiedWidth - gridWidth) / 2
        params.mRightPadding = params.mOccupiedWidth - gridWidth - params.mLeftPadding
        params.mBaseWidth = gridWidth
        params.mBaseHeight = (rows.size * (pitch - gap + rowGap)).roundToInt()
        params.mOccupiedHeight = reference?.mOccupiedHeight ?: (2 * inset + params.mBaseHeight - rowGap)
        val spareHeight = params.mOccupiedHeight - params.mBaseHeight + rowGap
        params.mTopPadding = spareHeight / 2
        params.mBottomPadding = spareHeight - params.mTopPadding
        params.mHorizontalGap = gap
        params.mVerticalGap = rowGap
        params.mRelativeHorizontalGap = gap.toFloat() / params.mOccupiedWidth
        params.mRelativeVerticalGap = rowGap.toFloat() / params.mOccupiedHeight
        for (row in rows) {
            val unused = (columns - row.sumOf { it.mWidth }).coerceAtLeast(0f)
            val stretch = row.firstOrNull { it.mCode == 32 } ?: row.firstOrNull { flexible(it) }
            if (stretch != null) stretch.mWidth += unused
            else if (unused > 0f) row.add(0, KeyParams.newSpacer(params, unused / 2))
            for (key in row) {
                key.mWidth /= columns
                key.mHeight = 1f / rows.size
            }
        }
    }

    private fun dashboardRows(base: List<List<KeyData>>): ArrayList<ArrayList<KeyParams>> {
        val result = ArrayList<ArrayList<KeyParams>>()
        for (r in 0..3) {
            val row = ArrayList<KeyParams>()
            fun add(key: KeyData, units: Float) {
                row.add(key.copy(newWidth = units / 14.48f).toKeyParams(params, defaultLabelFlags))
            }
            fun special(label: String, units: Float) = add(TextKeyData(label = label), units)
            // Spanish already provides ñ on long-press N. Keep the photographed
            // nine-letter home row when the locale appends it to QWERTY.
            val letters = base.getOrNull(r).orEmpty().let { keys ->
                if (r == 1 && params.mId.isAlphabetKeyboard &&
                    keys.joinToString("") { it.label }.equals("asdfghjklñ", ignoreCase = true))
                    keys.dropLast(1) else keys
            }
            val offset = if (r == 1 && letters.size == 10) 0f else listOf(0f, .5f, 1f, 0f)[r]
            if (r == 2) special(KeyLabel.SHIFT, offset)
            else if (offset > 0) row.add(KeyParams.newSpacer(params, offset / 14.48f))
            if (r < 3) {
                val suffix = if (r == 1 && letters.size == 10) 1.4f else listOf(1.4f, 1.9f, 3.4f)[r]
                val width = minOf(1f, (11.4f - offset - suffix) / letters.size.coerceAtLeast(1))
                val tail = 11.4f - offset - width * letters.size
                letters.forEach { add(it, width) }
                when (r) {
                    0 -> special(KeyLabel.DELETE, tail)
                    1 -> special(KeyLabel.ACTION, tail)
                    2 -> { special(",", 1f); special(".", 1f); special(KeyLabel.SHIFT, tail - 2f) }
                }
            } else {
                add(TextKeyData(label = "\u2304", code = KeyCode.IME_HIDE_UI), 1f)
                special(KeyLabel.SYMBOL_ALPHA, 1f)
                special(KeyLabel.SPACE, 5.4f)
                val extraSymbols = base.getOrNull(3).orEmpty()
                extraSymbols.forEach { add(it, 1f) }
                val remaining = 4 - extraSymbols.size
                if (!params.mId.isAlphabetKeyboard && remaining > 0) {
                    add(TextKeyData(label = "123", code = KeyCode.NUMPAD), 1f)
                    listOf(";", "!", "?").take(remaining - 1).forEach { special(it, 1f) }
                } else listOf("-", ";", "!", "?").take(remaining).forEach { special(it, 1f) }
            }
            row.add(KeyParams.newSpacer(params, .08f / 14.48f))
            val pad = listOf("789", "456", "123", "0.")[r]
            pad.forEach { special(it.toString(), if (it == '0') 2f else 1f) }
            result.add(row)
        }
        return result
    }

    private fun createRows(baseKeys: MutableList<MutableList<KeyData>>): ArrayList<ArrayList<KeyParams>> {
        // add padding for number layouts in landscape mode (maybe do it some other way later)
        if (params.mId.isNumberLayout && params.mId.mElementId != KeyboardId.ELEMENT_NUMPAD
                && context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            params.mLeftPadding = (params.mOccupiedWidth * 0.1f).toInt()
            params.mRightPadding = (params.mOccupiedWidth * 0.1f).toInt()
            params.mBaseWidth = params.mOccupiedWidth - params.mLeftPadding - params.mRightPadding
        }

        val numberRow = getNumberRow()
        addNumberRowOrPopupKeys(baseKeys, numberRow)
        if (params.mId.isAlphabetKeyboard)
            addSymbolPopupKeys(baseKeys)
        if (params.mId.isAlphaOrSymbolKeyboard && params.mId.mNumberRowEnabled) {
            val newLabelFlags = defaultLabelFlags or
                    if (Settings.getValues().mShowNumberRowHints) 0 else Key.LABEL_FLAGS_DISABLE_HINT_LABEL
            baseKeys.add(0, numberRow.mapTo(mutableListOf()) { it.copy(newLabelFlags = newLabelFlags) })
        }
        if (!params.mAllowRedundantPopupKeys)
            params.baseKeys = baseKeys.flatMap { row -> row.map { it.toKeyParams(params) } }

        val allFunctionalKeys = LayoutParser.parseLayout(LayoutType.FUNCTIONAL, params, context)
        adjustBottomFunctionalRowAndBaseKeys(allFunctionalKeys, baseKeys)

        if (allFunctionalKeys.none { it.singleOrNull()?.isKeyPlaceholder() == true })
            // add a placeholder so splitAt does what we really want
            allFunctionalKeys.add(0, mutableListOf(TextKeyData(type = KeyType.PLACEHOLDER)))

        val (functionalKeysTop, functionalKeysBottom) = allFunctionalKeys.splitAt { it.singleOrNull()?.isKeyPlaceholder() == true }

        // offset for bottom, relevant for getting correct functional key rows
        val bottomIndexOffset = baseKeys.size - functionalKeysBottom.size

        val functionalKeys = mutableListOf<Pair<List<KeyParams>, List<KeyParams>>>()
        val baseKeyParams = baseKeys.mapIndexed { i, it ->
            val row: List<KeyData> = if (params.mId.isAlphaOrSymbolKeyboard && i == baseKeys.lastIndex - 1 && params.setTabletExtraKeys) {
                // add bottom row extra keys
                val tabletExtraKeys = params.mLocaleKeyboardInfos.getTabletExtraKeys(params.mId.mElementId)
                tabletExtraKeys.first + it + tabletExtraKeys.second
            } else {
                it
            }

            // build list of functional keys of same size as baseKeys
            val functionalKeysFromTop = functionalKeysTop.getOrNull(i) ?: emptyList()
            val functionalKeysFromBottom = functionalKeysBottom.getOrNull(i - bottomIndexOffset) ?: emptyList()
            functionalKeys.add(getFunctionalKeysBySide(functionalKeysFromTop, functionalKeysFromBottom))

            row.map { key ->
                val extraFlags = if (key.label.length > 2 && key.label.codePointCount(0, key.label.length) > 2 && !isEmoji(key.label))
                        Key.LABEL_FLAGS_AUTO_X_SCALE
                    else 0
                if (DebugFlags.DEBUG_ENABLED)
                    Log.d(TAG, "adding key ${key.label}, ${key.code}")
                key.toKeyParams(params, defaultLabelFlags or extraFlags)
            }
        }
        return setReasonableWidths(baseKeyParams, functionalKeys)
    }

    /** interprets key width -1, adjusts row size to nicely fit on screen, adds spacers if necessary */
    private fun setReasonableWidths(bassKeyParams: List<List<KeyParams>>, functionalKeys: List<Pair<List<KeyParams>, List<KeyParams>>>): ArrayList<ArrayList<KeyParams>> {
        val keysInRows = ArrayList<ArrayList<KeyParams>>()
        // expand width = -1 keys and make sure rows fit on screen, insert spacers if necessary
        bassKeyParams.forEachIndexed { i, keys ->
            val (functionalKeysLeft, functionalKeysRight) = functionalKeys[i]
            // sum up width, excluding -1 elements (put those in a separate list)
            val varWidthKeys = mutableListOf<KeyParams>()
            var totalWidth = 0f
            val allKeys = (functionalKeysLeft + keys + functionalKeysRight)
            allKeys.forEach {
                if (it.mWidth == -1f) varWidthKeys.add(it)
                else totalWidth += it.mWidth
            }

            // set width for varWidthKeys
            if (varWidthKeys.isNotEmpty()) {
                val width = if (totalWidth + varWidthKeys.size * params.mDefaultKeyWidth > 1)
                    params.mDefaultKeyWidth // never go below default width
                else (1f - totalWidth) / varWidthKeys.size // split remaining space evenly
                varWidthKeys.forEach { it.mWidth = width }

                // re-calculate total width
                totalWidth = allKeys.sumOf { it.mWidth }
            }

            // re-scale total width, or add spacers (or do nothing if totalWidth is near 1)
            if (totalWidth < 0.9999f) { // add spacers
                val spacerWidth = (1f - totalWidth) / 2
                val paramsRow = ArrayList<KeyParams>(functionalKeysLeft + KeyParams.newSpacer(params, spacerWidth) + keys +
                        KeyParams.newSpacer(params, spacerWidth) + functionalKeysRight)
                keysInRows.add(paramsRow)
            } else {
                if (totalWidth > 1.0001f) { // re-scale total width
                    val normalKeysWith = keys.sumOf { it.mWidth }
                    val functionalKeysWidth = totalWidth - normalKeysWith
                    val scaleFactor = (1f - functionalKeysWidth) / normalKeysWith
                    // re-scale normal  keys if factor is > 0.82, otherwise re-scale all keys
                    if (scaleFactor > 0.82f) keys.forEach { it.mWidth *= scaleFactor }
                    else allKeys.forEach { it.mWidth /= totalWidth }
                }
                keysInRows.add(ArrayList(allKeys))
            }
        }

        // adjust last normal row key widths to be aligned with row above, assuming a reasonably close-to-default alpha / symbol layout
        // like in original layouts, e.g. for nordic and swiss layouts
        if (!params.mId.isAlphaOrSymbolKeyboard || bassKeyParams.size < 3 || bassKeyParams.last().isNotEmpty())
            return keysInRows
        val lastNormalRow = bassKeyParams[bassKeyParams.lastIndex - 1]
        val rowAboveLast = bassKeyParams[bassKeyParams.lastIndex - 2]
        val lastNormalRowKeyWidth = lastNormalRow.first().mWidth
        val rowAboveLastNormalRowKeyWidth = rowAboveLast.first().mWidth
        if (lastNormalRowKeyWidth <= rowAboveLastNormalRowKeyWidth + 0.0001f // no need
            || lastNormalRowKeyWidth / rowAboveLastNormalRowKeyWidth > 1.1f // don't resize on large size difference
            || lastNormalRow.any { it.isSpacer } || rowAboveLast.any { it.isSpacer } // annoying to deal with, and probably no resize wanted anyway
            || lastNormalRow.any { it.mWidth != lastNormalRowKeyWidth } || rowAboveLast.any { it.mWidth != rowAboveLastNormalRowKeyWidth })
            return keysInRows
        val numberOfKeysInLast = lastNormalRow.count { it.mBackgroundType == Key.BACKGROUND_TYPE_NORMAL }
        val widthBefore = numberOfKeysInLast * lastNormalRowKeyWidth
        val widthAfter = numberOfKeysInLast * rowAboveLastNormalRowKeyWidth
        val spacerWidth = (widthBefore - widthAfter) / 2
        // resize keys
        lastNormalRow.forEach { if (it.mBackgroundType == Key.BACKGROUND_TYPE_NORMAL) it.mWidth = rowAboveLastNormalRowKeyWidth }
        // add spacers
        val lastNormalFullRow = keysInRows[keysInRows.lastIndex - 1]
        lastNormalFullRow.add(lastNormalFullRow.indexOfFirst { it == lastNormalRow.first() }, KeyParams.newSpacer(params, spacerWidth))
        lastNormalFullRow.add(lastNormalFullRow.indexOfLast { it == lastNormalRow.last() } + 1, KeyParams.newSpacer(params, spacerWidth))

        return keysInRows
    }

    /**
     *  adds / removes keys to the bottom row
     *  assumes a close-to-default bottom row consisting only of functional keys
     *  does nothing if not isAlphaOrSymbolKeyboard or assumptions not met
     *  adds an empty row to baseKeys, to have a baseKey row for the bottom functional row
     */
    private fun adjustBottomFunctionalRowAndBaseKeys(allFunctionalKeys: MutableList<MutableList<KeyData>>, baseKeys: MutableList<MutableList<KeyData>>) {
        val functionalKeysBottom = allFunctionalKeys.lastOrNull() ?: return
        if (!params.mId.isAlphaOrSymbolKeyboard || functionalKeysBottom.isEmpty() || functionalKeysBottom.any { it.isKeyPlaceholder() })
            return
        // replace comma / period if 2 keys in normal bottom row
        if (baseKeys.last().size == 2) {
            val newComma = baseKeys.last()[0]
            functionalKeysBottom.replaceFirst(
                { it.label == KeyLabel.COMMA || it.groupId == KeyData.GROUP_COMMA},
                { newComma.copy(newGroupId = 1, newType = newComma.type, newLabelFlags = it.labelFlags or newComma.labelFlags) }
            )
            val newPeriod = baseKeys.last()[1]
            functionalKeysBottom.replaceFirst(
                { it.label == KeyLabel.PERIOD || it.groupId == KeyData.GROUP_PERIOD},
                { newPeriod.copy(newGroupId = 2, newType = newPeriod.type, newLabelFlags = it.labelFlags or newPeriod.labelFlags) }
            )
            baseKeys.removeAt(baseKeys.lastIndex)
        }
        // add zwnj key next to space if necessary
        val spaceIndex = functionalKeysBottom.indexOfFirst { it.label == KeyLabel.SPACE && it.width <= 0 } // width could be 0 or -1
        if (spaceIndex >= 0) {
            if (params.mLocaleKeyboardInfos.hasZwnjKey && params.mId.isAlphabetKeyboard) {
                functionalKeysBottom.add(spaceIndex + 1, TextKeyData(label = KeyLabel.ZWNJ))
            }
        }
        baseKeys.add(mutableListOf())
    }

    // ideally we would get all functional keys in a nice list of pairs from the start, but at least it works...
    private fun getFunctionalKeysBySide(functionalKeysFromTop: List<KeyData>, functionalKeysFromBottom: List<KeyData>): Pair<List<KeyParams>, List<KeyParams>> {
        val (functionalKeysFromTopLeft, functionalKeysFromTopRight) = functionalKeysFromTop.splitAt { it.isKeyPlaceholder() }
        val (functionalKeysFromBottomLeft, functionalKeysFromBottomRight) = functionalKeysFromBottom.splitAt { it.isKeyPlaceholder() }
        // functional keys from top rows are the outermost, if there are some in the same row
        functionalKeysFromTopLeft.addAll(functionalKeysFromBottomLeft)
        functionalKeysFromBottomRight.addAll(functionalKeysFromTopRight)
        val functionalKeysLeft = functionalKeysFromTopLeft.map { it.toKeyParams(params) }
        val functionalKeysRight = functionalKeysFromBottomRight.map { it.toKeyParams(params) }
        return functionalKeysLeft to functionalKeysRight
    }

    private fun addNumberRowOrPopupKeys(baseKeys: MutableList<MutableList<KeyData>>, numberRow: MutableList<KeyData>) {
        if (!params.mId.mNumberRowEnabled && params.mId.mNumberRowInSymbols && params.mId.mElementId == KeyboardId.ELEMENT_SYMBOLS) {
            // replace first symbols row with number row, but use the labels as popupKeys
            val numberRowCopy = numberRow.toMutableList()
            numberRowCopy.forEachIndexed { index, keyData -> keyData.popup.symbol = baseKeys[0].getOrNull(index)?.label }
            baseKeys[0] = numberRowCopy
        } else if (!params.mId.mNumberRowEnabled && params.mId.isAlphabetKeyboard && !hasBuiltInNumbers()) {
            if (baseKeys[0].any { it.popup.main != null || !it.popup.relevant.isNullOrEmpty() } // first row of baseKeys has any layout popup key
                && params.mPopupKeyLabelSources.let {
                    val layout = it.indexOf(POPUP_KEYS_LAYOUT)
                    val number = it.indexOf(POPUP_KEYS_NUMBER)
                    layout != -1 && layout < number // layout before number label
                }
            ) {
                // remove number from labels, to avoid awkward mix of numbers and others caused by layout popup keys
                params.mPopupKeyLabelSources.remove(POPUP_KEYS_NUMBER)
            }
            // add number to the first first row
            baseKeys.first().forEachIndexed { index, keyData -> keyData.popup.numberLabel = numberRow.getOrNull(index)?.label }
        }
    }

    private fun addSymbolPopupKeys(baseKeys: MutableList<MutableList<KeyData>>) {
        val layout = LayoutParser.parseLayout(LayoutType.SYMBOLS, params, context)
        layout.forEachIndexed { i, row ->
            val baseRow = baseKeys.getOrNull(i) ?: return@forEachIndexed
            row.forEachIndexed { j, key ->
                baseRow.getOrNull(j)?.popup?.symbol = key.label
            }
        }
    }

    private fun getNumberRow(): MutableList<KeyData> {
        val row = LayoutParser.parseLayout(LayoutType.NUMBER_ROW, params, context).first()
        val localizedNumbers = params.mLocaleKeyboardInfos.localizedNumberKeys
        if (localizedNumbers?.size != 10) return row
        if (Settings.getValues().mLocalizedNumberRow) {
            // replace 0-9 with localized numbers, and move latin number into popup
            for (i in row.indices) {
                val key = row[i]
                val number = key.label.toIntOrNull() ?: continue
                when (number) {
                    0 -> row[i] = key.copy(newLabel = localizedNumbers[9], newCode = KeyCode.UNSPECIFIED, newPopup = SimplePopups(listOf(key.label)).merge(key.popup))
                    in 1..9 -> row[i] = key.copy(newLabel = localizedNumbers[number - 1], newCode = KeyCode.UNSPECIFIED, newPopup = SimplePopups(listOf(key.label)).merge(key.popup))
                }
            }
        } else {
            // add localized numbers to popups on 0-9
            for (i in row.indices) {
                val key = row[i]
                val number = key.label.toIntOrNull() ?: continue
                when (number) {
                    0 -> row[i] = key.copy(newPopup = SimplePopups(listOf(localizedNumbers[9])).merge(key.popup))
                    in 1..9 -> row[i] = key.copy(newPopup = SimplePopups(listOf(localizedNumbers[number - 1])).merge(key.popup))
                }
            }
        }
        return row
    }

    // some layouts have numbers hardcoded in the main layout (pcqwerty as keys, and others as popups)
    private fun hasBuiltInNumbers() = params.mId.mSubtype.mainLayoutName == "pcqwerty"
            || (Settings.getValues().mPopupKeyTypes.contains(POPUP_KEYS_LAYOUT)
                && params.mId.mSubtype.mainLayoutName in listOf("lao", "thai", "korean_sebeolsik_390", "korean_sebeolsik_final")
            )

    companion object {
        private const val TAG = "KeyboardParser"
    }

}
