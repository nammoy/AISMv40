package com.app.aisheildme.namtran.tier3_negotiator.di

import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.AccountsTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.BankingTools
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.ChargesTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.SpendingTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.SubscriptionsTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.AllergiesTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.AppointmentsTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.DoctorsTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.HealthTools
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.MedicationsTool
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.NextAppointmentTool
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskHandler
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.Multibinds
import dagger.multibindings.StringKey

/**
 * The compiled tools, keyed by the `impl_key` their `tool_registry` rows name (step 2.0c), and the
 * escape-hatch handlers an agent may name with `handler_key` (none yet). Adding a tool means a
 * class, a binding here and a row in a seed file; AgentCatalogValidator reports any mismatch.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AgentToolModule {

    @Multibinds
    abstract fun agentTools(): Map<String, AgentTool>

    @Multibinds
    abstract fun agentHandlers(): Map<String, TaskHandler>

    @Binds @IntoMap @StringKey(HealthTools.NEXT_APPOINTMENT)
    abstract fun nextAppointment(tool: NextAppointmentTool): AgentTool

    @Binds @IntoMap @StringKey(HealthTools.APPOINTMENTS)
    abstract fun appointments(tool: AppointmentsTool): AgentTool

    @Binds @IntoMap @StringKey(HealthTools.MEDICATIONS)
    abstract fun medications(tool: MedicationsTool): AgentTool

    @Binds @IntoMap @StringKey(HealthTools.ALLERGIES)
    abstract fun allergies(tool: AllergiesTool): AgentTool

    @Binds @IntoMap @StringKey(HealthTools.DOCTORS)
    abstract fun doctors(tool: DoctorsTool): AgentTool

    @Binds @IntoMap @StringKey(BankingTools.ACCOUNTS)
    abstract fun bankAccounts(tool: AccountsTool): AgentTool

    @Binds @IntoMap @StringKey(BankingTools.SPENDING)
    abstract fun spending(tool: SpendingTool): AgentTool

    @Binds @IntoMap @StringKey(BankingTools.SUBSCRIPTIONS)
    abstract fun subscriptions(tool: SubscriptionsTool): AgentTool

    @Binds @IntoMap @StringKey(BankingTools.CHARGES)
    abstract fun charges(tool: ChargesTool): AgentTool
}
