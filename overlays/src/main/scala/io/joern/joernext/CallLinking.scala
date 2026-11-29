package io.joern.joernext

import io.nyxfoundation.joernext.overlays.NameBasedCallLinkerPass
import io.shiftleft.semanticcpg.layers.{LayerCreator, LayerCreatorContext, LayerCreatorOptions}

/** Links calls the frontend left unresolved to the project method they most likely mean, by the receiver's declared
  * type first and by a unique name second. See [[io.nyxfoundation.joernext.overlays.NameBasedCallLinker]].
  *
  * In the Joern console after installing the plugin: `run.calllinking`.
  */
object CallLinking {
  val overlayName: String = "callLinking"
  val description: String = "Links unresolved calls to the project method of the same receiver type or unique name"

  def defaultOpts = new CallLinkingOptions()
}

class CallLinkingOptions() extends LayerCreatorOptions

class CallLinking(opts: CallLinkingOptions = CallLinking.defaultOpts) extends LayerCreator {
  override val overlayName: String = CallLinking.overlayName
  override val description: String = CallLinking.description

  override def create(context: LayerCreatorContext): Unit =
    new NameBasedCallLinkerPass(context.cpg).createAndApply()
}
