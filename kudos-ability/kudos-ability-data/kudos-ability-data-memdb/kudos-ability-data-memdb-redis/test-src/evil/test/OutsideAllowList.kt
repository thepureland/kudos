package evil.test

import java.io.Serializable

/**
 * Test-only serializable type deliberately placed outside every default deserialization allow-list
 * prefix, standing in for a gadget class an attacker could plant in Redis.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
data class OutsideAllowList(val value: String = "") : Serializable
