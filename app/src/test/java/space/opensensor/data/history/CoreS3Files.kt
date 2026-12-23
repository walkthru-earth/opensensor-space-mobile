package space.opensensor.data.history

import space.opensensor.model.BundledCatalog

/**
 * Reads every file as the bundled CoreS3 template. The device fixtures predate the bundled dict, so
 * the default [FileTemplates.BUNDLED] gives them rows and no metric values.
 */
val CoreS3Files: FileTemplates = checkNotNull(BundledCatalog.template("66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6")).let { t -> FileTemplates { _, _ -> t } }
