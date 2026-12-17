package com.camflow.core.edit

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thread-safe in-memory clipboard for Quick Edit Copy/Paste recipes shared across
 * Live Preview (#3) and Gallery (#4).
 */
class EditRecipeClipboard {
    private val _copiedRecipe = MutableStateFlow<EditRecipe?>(null)
    val copiedRecipe: StateFlow<EditRecipe?> = _copiedRecipe.asStateFlow()

    fun copy(recipe: EditRecipe) {
        _copiedRecipe.value = recipe.normalized()
    }

    fun clear() {
        _copiedRecipe.value = null
    }
}
