package app.fynlo.data

enum class SettlementMode(val label: String, val paid: Boolean) {
    OTHER_LEDGER("Paid from another ledger", true),
    OUTSIDE("Paid outside Fynlo", true),
    WAIVER("Waived", false),
    UNCONFIRMED("Needs confirmation", false),
}
