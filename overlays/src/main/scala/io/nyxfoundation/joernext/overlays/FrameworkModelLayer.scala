package io.nyxfoundation.joernext.overlays

import io.shiftleft.semanticcpg.layers.{LayerCreator, LayerCreatorContext, LayerCreatorOptions}

object FrameworkModelLayer {
  val overlayName: String = "frameworkModels"
  val description: String = "Tags framework entry points (ENTRY_POINT) and taint sources and sinks (SOURCE, SINK)"

  def defaultOpts = new FrameworkModelLayerOptions()
}

class FrameworkModelLayerOptions(var models: Option[List[FrameworkModel]] = None) extends LayerCreatorOptions

/** The overlay applied after the default Joern layers. It is also the entry point of the Joern plugin zip
  * built from this module (`run.frameworkModels` in the Joern console once installed).
  */
class FrameworkModelLayer(opts: FrameworkModelLayerOptions = FrameworkModelLayer.defaultOpts) extends LayerCreator {
  override val overlayName: String = FrameworkModelLayer.overlayName
  override val description: String = FrameworkModelLayer.description

  override def create(context: LayerCreatorContext): Unit = {
    val models = opts.models.getOrElse(FrameworkModels.applicable(context.cpg))
    new EntryPointTagPass(context.cpg, models).createAndApply()
    new SourceSinkTagPass(context.cpg).createAndApply()
  }
}
