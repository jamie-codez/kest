package io.kest.commander

import io.kest.core.Injectable
import io.kest.core.Module

@Injectable
class CommanderService

/** Import with: imports = [CommanderModule::class] */
@Module(providers = [CommanderService::class], exports = [CommanderService::class])
class CommanderModule
