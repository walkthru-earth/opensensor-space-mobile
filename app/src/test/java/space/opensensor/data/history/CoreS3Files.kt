package space.opensensor.data.history

import space.opensensor.model.BundledCatalog

/**
 * Reads every file as the bundled CoreS3 template. The device fixtures predate the bundled dict, so
 * the default [FileTemplates.BUNDLED] gives them rows and no metric values.
 */
val CoreS3Files: FileTemplates = checkNotNull(BundledCatalog.template("336d7e6c887e32ec5f6c8daf707883a3da584868dae01a9ce310f8745fe50309")).let { t -> FileTemplates { _, _ -> t } }
