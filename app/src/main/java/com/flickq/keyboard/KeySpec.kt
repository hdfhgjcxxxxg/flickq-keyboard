package com.flickq.keyboard

enum class FlickDirection {
    CENTER, LEFT, RIGHT, UP, DOWN, UP_LEFT, UP_RIGHT, DOWN_LEFT, DOWN_RIGHT
}

data class KeySpec(
    val label: String,
    val center: String,
    val left: String? = null,
    val right: String? = null,
    val up: String? = null,
    val down: String? = null,
    val upLeft: String? = null,
    val upRight: String? = null,
    val downLeft: String? = null,
    val downRight: String? = null,
    val weight: Float = 1f,
    val special: Boolean = false
) {
    fun token(direction: FlickDirection): String? = when (direction) {
        FlickDirection.CENTER -> center
        FlickDirection.LEFT -> left
        FlickDirection.RIGHT -> right
        FlickDirection.UP -> up
        FlickDirection.DOWN -> down
        FlickDirection.UP_LEFT -> upLeft
        FlickDirection.UP_RIGHT -> upRight
        FlickDirection.DOWN_LEFT -> downLeft
        FlickDirection.DOWN_RIGHT -> downRight
    }
}

enum class KeyboardMode { ENGLISH, JAPANESE, SYMBOLS, EMOJI }
