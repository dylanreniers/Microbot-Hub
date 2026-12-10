package net.runelite.client;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import net.runelite.client.plugins.custom.arrowmaker.ArrowPlugin;
import net.runelite.client.plugins.custom.custommixology.CustomMixologyPlugin;
import net.runelite.client.plugins.microbot.GiantSeaweedFarmer.GiantSeaweedFarmerPlugin;
import net.runelite.client.plugins.microbot.agentserver.AgentServerPlugin;
import net.runelite.client.plugins.microbot.aiofighter.AIOFighterPlugin;
import net.runelite.client.plugins.microbot.aiomagic.AIOMagicPlugin;
import net.runelite.client.plugins.microbot.autobankstander.AutoBankStanderPlugin;
import net.runelite.client.plugins.microbot.banksbankstander.BanksBankStanderPlugin;
import net.runelite.client.plugins.microbot.banksshopper.BanksShopperPlugin;
import net.runelite.client.plugins.microbot.birdhouseruns.FornBirdhouseRunsPlugin;
import net.runelite.client.plugins.microbot.cgprep.CgPrepPlugin;
import net.runelite.client.plugins.microbot.cooking.AutoCookingPlugin;
import net.runelite.client.plugins.microbot.dropyramidplunder.DroPyramidPlunderPlugin;
import net.runelite.client.plugins.microbot.farmtreerun.FarmTreeRunPlugin;
import net.runelite.client.plugins.microbot.housetab.HouseTabPlugin;
import net.runelite.client.plugins.microbot.mixology.MixologyPlugin;
import net.runelite.client.plugins.microbot.nmz.NmzPlugin;
import net.runelite.client.plugins.microbot.sailing.MSailingPlugin;

import net.runelite.client.plugins.agility.AgilityPlugin;
import net.runelite.client.plugins.microbot.agility.MicroAgilityPlugin;
import net.runelite.client.plugins.microbot.autogauntletprayer.AutoGauntletPrayerPlugin;
import net.runelite.client.plugins.microbot.cannonballsmelter.CannonballSmelterPlugin;
import net.runelite.client.plugins.microbot.herbrun.HerbrunPlugin;
import net.runelite.client.plugins.microbot.mmcaves.MmCavesPlugin;
import net.runelite.client.plugins.microbot.sulphurnaguafigther.SulphurNaguaPlugin;
import net.runelite.client.plugins.microbot.tempoross.TemporossPlugin;
import net.runelite.client.plugins.microbot.toweroflife_creaturecreation.TowerOfLifeCCPlugin;
import net.runelite.client.plugins.microbot.varrockanvil.VarrockAnvilPlugin;
import net.runelite.client.plugins.microbot.vorkath.VorkathPlugin;
import net.runelite.client.plugins.microbot.woodcutting.AutoWoodcuttingPlugin;
import net.runelite.client.plugins.nightmarezone.NightmareZonePlugin;

public class Microbot
{

	private static final Class<?>[] debugPlugins = {
			AgentServerPlugin.class,
			AgilityPlugin.class,
			SulphurNaguaPlugin.class,
			CannonballSmelterPlugin.class,
			MicroAgilityPlugin.class,
			AutoGauntletPrayerPlugin.class,
			MmCavesPlugin.class,
			HerbrunPlugin.class,
			TemporossPlugin.class,
			VarrockAnvilPlugin.class,
			AIOMagicPlugin.class,
			FornBirdhouseRunsPlugin.class,
			GiantSeaweedFarmerPlugin.class,
			AIOFighterPlugin.class,
			MSailingPlugin.class,
			AutoWoodcuttingPlugin.class,
			BanksShopperPlugin.class,
			HouseTabPlugin.class,
			FarmTreeRunPlugin.class,
			BanksBankStanderPlugin.class,
			AutoBankStanderPlugin.class,
			TowerOfLifeCCPlugin.class,
			FornBirdhouseRunsPlugin.class,
			MixologyPlugin.class,
			ArrowPlugin.class,
			VorkathPlugin.class,
			NmzPlugin.class,
			CustomMixologyPlugin.class,
			DroPyramidPlunderPlugin.class,
			AutoCookingPlugin.class
//			CgPrepPlugin.class
	};

	public static void main(String[] args) throws Exception
	{
		List<Class<?>> _debugPlugins = Arrays.stream(debugPlugins).collect(Collectors.toList());
		RuneLiteDebug.pluginsToDebug.addAll(_debugPlugins);

		// Hot-reload: deploy every @UnderDevelopment plugin once the agent server
		// is up, so they come up reloadable without any per-restart step.
		UnderDevelopmentAutoDeployer.launch();

		RuneLiteDebug.main(args);
	}
}
