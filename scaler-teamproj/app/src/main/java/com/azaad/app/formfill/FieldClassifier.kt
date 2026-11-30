package com.azaad.app.formfill

import com.azaad.app.accessibility.ActionableElement

enum class FieldCategory(val spokenPromptName: String) {
    FULL_NAME("full name"),
    FIRST_NAME("first name"),
    LAST_NAME("last name"),
    EMAIL("email address"),
    PHONE("phone number"),
    USERNAME("username"),
    ORGANISATION("organisation name"),
    ADDRESS("address"),
    UNKNOWN("unknown field"),
}

/**
 * Classifies editable form fields strictly from local accessible labels and hints.
 * Unknown or ambiguous labels are skipped.
 */
object FieldClassifier {
    private val exactMappings: List<Pair<FieldCategory, List<String>>> = listOf(
        FieldCategory.FIRST_NAME to listOf("first name", "given name", "fname"),
        FieldCategory.LAST_NAME to listOf("last name", "surname", "family name", "lname"),
        FieldCategory.FULL_NAME to listOf("full name", "your name", "name"),
        FieldCategory.EMAIL to listOf("email", "email address", "e-mail", "e-mail address", "work email"),
        FieldCategory.PHONE to listOf("phone", "phone number", "mobile", "mobile number", "telephone", "contact number"),
        FieldCategory.USERNAME to listOf("username", "user name", "handle"),
        FieldCategory.ORGANISATION to listOf("company", "organisation", "organization", "business name", "company name"),
        FieldCategory.ADDRESS to listOf("address", "street address", "city", "postal code", "zip code", "country"),
    )

    fun classify(element: ActionableElement): FieldCategory {
        if (!element.isEditable || SensitiveFieldDetector.isSensitive(element)) {
            return FieldCategory.UNKNOWN
        }
        val rawLabel = (element.accessibleName ?: element.hint ?: "").lowercase()
            .replace("*", "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (rawLabel.isEmpty()) return FieldCategory.UNKNOWN

        for ((category, terms) in exactMappings) {
            if (terms.any { rawLabel == it || rawLabel.contains(it) }) {
                return category
            }
        }
        return FieldCategory.UNKNOWN
    }
}
