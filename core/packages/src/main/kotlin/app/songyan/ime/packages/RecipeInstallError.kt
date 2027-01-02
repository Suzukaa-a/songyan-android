package app.songyan.ime.packages

/**
 * One failed step of a scheme-package operation, mirroring iOS `RecipeInstallError`.
 *
 * The subtype is stable API; [message] carries developer-facing detail only. User-facing copy is
 * selected by the caller from the subtype and lives in `strings.xml`, so this module never
 * hardcodes UI text.
 */
sealed class RecipeInstallError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** A recipe or package manifest is malformed; [detail] names the offending statement. */
    class InvalidManifest(
        val detail: String,
    ) : RecipeInstallError("invalid manifest: " + detail)

    /** A resource, patch target or file tree failed validation; [detail] names the rule. */
    class InvalidResource(
        val detail: String,
        val file: String? = null,
    ) : RecipeInstallError("invalid resource: " + detail)
}
