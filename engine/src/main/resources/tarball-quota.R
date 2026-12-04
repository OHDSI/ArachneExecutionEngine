# The engine and the primary R process hold the same inode through job completion.
# Truncating the open file needs neither a free block nor a directory entry.
local({
  marker <- "@quotaMarker@"
  if (file.exists(marker)) {
    workspace <- getwd()
    stat <- Sys.which("stat")
    signal <- file(marker, open = "r+b")
    unlink(marker)
    checkQuota <- function(...) {
      tryCatch(suppressWarnings({
        counters <- system2(stat, c("-f", "-c", "'%a %d'", "--", shQuote(workspace)),
                            stdout = TRUE, stderr = FALSE)
        if (length(counters) == 1L && "0" %in% strsplit(counters, " ", fixed = TRUE)[[1L]]) {
          seek(signal, 0, rw = "write")
          truncate(signal)
        }
      }), error = function(e) NULL)
    }
    if (exists("globalCallingHandlers", baseenv(), inherits = FALSE)) {
      globalCallingHandlers(
        error = checkQuota,
        warning = function(w) {
          if (grepl("No space left on device|Disk quota exceeded", conditionMessage(w))) checkQuota()
        }
      )
    } else {
      previous <- getOption("error")
      options(error = function() {
        checkQuota()
        if (is.function(previous)) previous() else eval(previous, globalenv())
      })
    }
  }
})
