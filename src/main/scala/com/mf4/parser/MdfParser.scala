package com.mf4.parser

import com.mf4.blocks.IdBlock
import com.mf4.io.BinarySource
import com.mf4.model.Mdf4File

/**
 * Version-dispatching entry point: reads the ID block and delegates to the
 * MDF4 or MDF3 parser, both of which return the common [[Mdf4File]] model.
 * Use this from the Spark layer and tests so `.mf4`, `.mdf` and `.dat` files
 * are all handled transparently.
 */
object MdfParser {
  def parse(src: BinarySource): Mdf4File = {
    val id = IdBlock.read(src)
    if (id.isVersion4) Mdf4Parser.parse(src)
    else Mdf3Parser.parse(src)
  }
}
