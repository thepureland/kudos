package io.kudos.ai.contexttest.fixture

import io.kudos.context.init.IComponentInitializer

/**
 * Probe initializer placed under the `io.kudos.ai` root, which is where kudos-ai's ability
 * modules live. ComponentInitializerSelectorTest asserts that the selector picks it up.
 *
 * Deliberately side-effect free: being under a scanned root, it is also imported into the
 * Spring test contexts of other tests in this module.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
class AiRootProbeInitializer : IComponentInitializer {
    override fun getComponentName() = "ai-root-probe"
}
