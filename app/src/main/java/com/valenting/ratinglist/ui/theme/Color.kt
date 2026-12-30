package com.valenting.ratinglist.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** Semantic colours shared by all Rating List screens. */
@Immutable
data class RatingListColors(
    val primary: Color,
    val secondary: Color,
    val background: Color,
    val card: Color,
    val detailPanel: Color,
    val standardButton: Color,
    val input: Color,
    val bar: Color,
    val border: Color,
    val highlightBorder: Color,
    val text: Color,
    val muted: Color,
    val onPrimary: Color,
    val duplicate: Color,
    val duplicateWarning: Color,
    val onDestructive: Color,
    val archive: Color,
    val dialogAction: Color,
    val addition: Color,
)

internal val LightRatingListColors = RatingListColors(
    primary = Color(0xFFFFCB05),
    secondary = Color(0xFFE5A52C),
    background = Color(0xFFFFF0C2),
    card = Color(0xFFFFE29A),
    detailPanel = Color(0xFFFFE29A),
    standardButton = Color(0xFFFFE29A),
    input = Color(0xFFFFF8DE),
    bar = Color(0xFFF5D17A),
    border = Color(0xFFD6B35C),
    highlightBorder = Color(0xFF3D2B13),
    text = Color(0xFF3D2B13),
    muted = Color(0xFF806333),
    onPrimary = Color(0xFF382700),
    duplicate = Color(0xFFA92C38),
    duplicateWarning = Color(0xFF8A4300),
    onDestructive = Color(0xFFFFF0C2),
    archive = Color(0xFF1D5A9C),
    dialogAction = Color(0xFF3D2B13),
    addition = Color(0xFF285B29),
)

internal val DarkRatingListColors = RatingListColors(
    primary = Color(0xFFFFCB05),
    secondary = Color(0xFFC99529),
    background = Color(0xFF2C2116),
    card = Color(0xFF80602F),
    detailPanel = Color(0xFF4D3B20),
    standardButton = Color(0xFF4D3B20),
    input = Color(0xFF392B19),
    bar = Color(0xFF3E301B),
    border = Color(0xFF806333),
    highlightBorder = Color(0xFFFFCB05),
    text = Color(0xFFFFF0C2),
    muted = Color(0xFFDCC18A),
    onPrimary = Color(0xFF382700),
    duplicate = Color(0xFFFF9994),
    duplicateWarning = Color(0xFFFFB45C),
    onDestructive = Color(0xFF382700),
    archive = Color(0xFF8FCBFF),
    dialogAction = Color(0xFFFFCB05),
    addition = Color(0xFFA9E6A3),
)
