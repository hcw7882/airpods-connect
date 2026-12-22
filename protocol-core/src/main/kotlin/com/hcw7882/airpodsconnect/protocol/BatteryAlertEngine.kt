package com.hcw7882.airpodsconnect.protocol

enum class BatteryComponent(val label: String) {
    LEFT("Left AirPod"),
    RIGHT("Right AirPod"),
    CASE("MagSafe Case"),
}

sealed interface BatteryAlert {
    data class LowBattery(val component: BatteryComponent, val percent: Int) : BatteryAlert
    data class FullyCharged(val component: BatteryComponent) : BatteryAlert
}

/**
 * Pure-JVM hysteresis alert engine preventing duplicate or morning case-open notification spam.
 *
 * Rules:
 * - Initial readings per component are seeded silently (never fire FullyCharged on first observation).
 * - LowBattery fires once when discharging and percent <= lowThresholdPercent (re-arms at >= lowResetPercent or charging).
 * - FullyCharged fires ONLY on an observed `< 100% -> 100%` transition while charging (re-arms when unplugged or <= fullResetPercent).
 */
class BatteryAlertEngine(
    private val lowThresholdPercent: Int = 15,
    private val lowResetPercent: Int = 25,
    private val fullResetPercent: Int = 95,
) {
    private val lowAlerted = mutableSetOf<BatteryComponent>()
    private val fullAlerted = mutableSetOf<BatteryComponent>()
    private val lastPercent = mutableMapOf<BatteryComponent, Int>()

    fun evaluate(battery: BatteryState, alertsEnabled: Boolean): List<BatteryAlert> {
        val alerts = mutableListOf<BatteryAlert>()
        checkComponent(BatteryComponent.LEFT, battery.leftPercent, battery.leftCharging, alertsEnabled, alerts)
        checkComponent(BatteryComponent.RIGHT, battery.rightPercent, battery.rightCharging, alertsEnabled, alerts)
        checkComponent(BatteryComponent.CASE, battery.casePercent, battery.caseCharging, alertsEnabled, alerts)
        return alerts
    }

    fun reset() {
        lowAlerted.clear()
        fullAlerted.clear()
        lastPercent.clear()
    }

    private fun checkComponent(
        component: BatteryComponent,
        percent: Int?,
        charging: Boolean,
        alertsEnabled: Boolean,
        out: MutableList<BatteryAlert>,
    ) {
        if (percent == null) return

        val prev = lastPercent[component]
        lastPercent[component] = percent

        // Seed initial reading silently to prevent startup/morning case-open alert spam
        if (prev == null) {
            if (charging && percent >= 100) {
                fullAlerted.add(component)
            }
            if (!charging && percent <= lowThresholdPercent) {
                lowAlerted.add(component)
            }
            return
        }

        // Low battery hysteresis
        if (!charging && percent <= lowThresholdPercent) {
            if (alertsEnabled && lowAlerted.add(component)) {
                out.add(BatteryAlert.LowBattery(component, percent))
            }
        } else if (percent >= lowResetPercent || charging) {
            lowAlerted.remove(component)
        }

        // Full charge hysteresis: fire only on an actual <100% -> 100% transition while charging
        if (charging && percent >= 100 && prev < 100) {
            if (alertsEnabled && fullAlerted.add(component)) {
                out.add(BatteryAlert.FullyCharged(component))
            }
        } else if (!charging || percent <= fullResetPercent) {
            fullAlerted.remove(component)
        }
    }
}
