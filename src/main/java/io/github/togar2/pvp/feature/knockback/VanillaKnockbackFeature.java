package io.github.togar2.pvp.feature.knockback;

import io.github.togar2.pvp.events.EntityKnockbackEvent;
import io.github.togar2.pvp.feature.FeatureType;
import io.github.togar2.pvp.feature.config.DefinedFeature;
import io.github.togar2.pvp.feature.config.FeatureConfiguration;
import io.github.togar2.pvp.player.CombatPlayer;
import io.github.togar2.pvp.utils.CombatVersion;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.damage.Damage;
import net.minestom.server.event.EventDispatcher;
import net.minestom.server.network.packet.server.play.HitAnimationPacket;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Vanilla implementation of {@link KnockbackFeature}
 */
public class VanillaKnockbackFeature implements KnockbackFeature {
	public static final DefinedFeature<VanillaKnockbackFeature> DEFINED = new DefinedFeature<>(
			FeatureType.KNOCKBACK, VanillaKnockbackFeature::new,
			FeatureType.VERSION
	);
	
	private final FeatureConfiguration configuration;
	
	private CombatVersion version;
	
	public VanillaKnockbackFeature(FeatureConfiguration configuration) {
		this.configuration = configuration;
	}
	
	@Override
	public void initDependencies() {
		this.version = configuration.get(FeatureType.VERSION);
	}
	
	@Override
	public boolean applyDamageKnockback(Damage damage, LivingEntity target) {
		double dx, dz;
		Entity attacker = damage.getAttacker();
		Entity source = damage.getSource();

		if (source instanceof AbstractArrow arrow && attacker == target) {
			Vec arrowVel = arrow.getVelocity();
			Vec targetVel = target.getVelocity();

			double arrowHorizSq = ((arrowVel.x() * arrowVel.x()) + (arrowVel.z() * arrowVel.z()));
			double arrowVertSq  = (arrowVel.y() * arrowVel.y());
			double targetHorizSq = ((targetVel.x() * targetVel.x()) + (targetVel.z() * targetVel.z()));

			// Tru using the arrow's travel direction for knockback of where
			// the hit came from. arrowHorizSq > arrowVertSq so a nearly vertical arrow
			// doesn't produce random sideways knockback
			if ((arrowHorizSq > arrowVertSq) && (arrowHorizSq > 1.0)) {
				dx = -arrowVel.x();
				dz = -arrowVel.z();
				// Arrow direction isn't usable (too vertical or too slow), so use target's movement direction instead
			} else if (targetHorizSq > 1.0) {
				dx = -targetVel.x();
				dz = -targetVel.z();
				// Both velocities are useless. Use target facing yaw for direction.
			} else {
				double yawRad = Math.toRadians(target.getPosition().yaw());
				dx = Math.sin(yawRad);
				dz = -Math.cos(yawRad);
			}
		} else {
			dx = (attacker != null ? attacker.getPosition().x() : 0) - target.getPosition().x();
			dz = (attacker != null ? attacker.getPosition().z() : 0) - target.getPosition().z();
		}

		// Randomize direction
		ThreadLocalRandom random = ThreadLocalRandom.current();
		while (dx * dx + dz * dz < 0.0001) {
			dx = random.nextDouble(-1, 1) * 0.01;
			dz = random.nextDouble(-1, 1) * 0.01;
		}

		// Set the velocity
		return applyKnockback(
				target, attacker, source,
				EntityKnockbackEvent.KnockbackType.DAMAGE, 0,
				dx, dz, version.legacy()
		);
	}
	
	@Override
	public boolean applyAttackKnockback(LivingEntity attacker, LivingEntity target, int knockback) {
		if (knockback <= 0) return false;
		
		// If legacy, attacker velocity is reduced before the knockback
		if (version.legacy() && attacker instanceof CombatPlayer custom)
			custom.afterSprintAttack();
		
		double dx = Math.sin(Math.toRadians(attacker.getPosition().yaw()));
		double dz = -Math.cos(Math.toRadians(attacker.getPosition().yaw()));
		
		if (!applyKnockback(
				target, attacker, attacker,
				EntityKnockbackEvent.KnockbackType.ATTACK, knockback,
				dx, dz, version.legacy()
		)) return false;
		
		// If not legacy, attacker velocity is reduced after the knockback
		if (version.modern() && attacker instanceof CombatPlayer custom)
			custom.afterSprintAttack();
		
		attacker.setSprinting(false);
		return true;
	}
	
	@Override
	public boolean applySweepingKnockback(LivingEntity attacker, LivingEntity target) {
		double dx = Math.sin(Math.toRadians(attacker.getPosition().yaw()));
		double dz = -Math.cos(Math.toRadians(attacker.getPosition().yaw()));
		
		return applyKnockback(
				target, attacker, null,
				EntityKnockbackEvent.KnockbackType.SWEEPING, 0,
				dx, dz, version.legacy()
		);
	}
	
	public record KnockbackValues(
			Vec horizontalModifier,
			double vertical, double verticalLimit,
			EntityKnockbackEvent.AnimationType animationType
	) {}
	
	protected @Nullable KnockbackValues prepareKnockback(LivingEntity target, Entity attacker, @Nullable Entity source,
	                                                     EntityKnockbackEvent.KnockbackType type, int extraKnockback,
	                                                     double dx, double dz, boolean legacy) {
		var animationType = legacy
				? EntityKnockbackEvent.AnimationType.FIXED
				: type == EntityKnockbackEvent.KnockbackType.DAMAGE
						? EntityKnockbackEvent.AnimationType.DIRECTIONAL
						: EntityKnockbackEvent.AnimationType.FIXED;
		EntityKnockbackEvent knockbackEvent = new EntityKnockbackEvent(target, source == null ? attacker : source, type, animationType);
		EventDispatcher.call(knockbackEvent);
		if (knockbackEvent.isCancelled()) return null;
		
		KnockbackSettings settings = knockbackEvent.getSettings();
		
		double kbResistance = target.getAttributeValue(Attribute.KNOCKBACK_RESISTANCE);
		double horizontal, vertical;
		if (extraKnockback <= 0) {
			// Default knockback
			horizontal = settings.horizontal();
			vertical = settings.vertical();
		} else {
			// Extra knockback
			double baseVertical = legacy ?
					settings.extraVertical() : // Legacy: defaults to 0.1
					settings.vertical() + settings.extraVertical(); // Modern: defaults to 0.1 + 0.4 = 0.5
			
			horizontal = settings.extraHorizontal() * extraKnockback;
			vertical = baseVertical * extraKnockback;
		}
		
		horizontal *= (1 - kbResistance);
		vertical *= (1 - kbResistance);
		if (horizontal <= 0 && vertical <= 0) return null;
		
		Vec horizontalModifier = new Vec(dx, dz).normalize().mul(horizontal);
		return new KnockbackValues(horizontalModifier, vertical, settings.verticalLimit(), knockbackEvent.getAnimationType());
	}
	
	protected boolean applyKnockback(LivingEntity target, Entity attacker, @Nullable Entity source,
	                                 EntityKnockbackEvent.KnockbackType type, int extraKnockback,
	                                 double dx, double dz, boolean legacy) {
		KnockbackValues values = prepareKnockback(target, attacker, source, type, extraKnockback, dx, dz, legacy);
		if (values == null) return false;
		
		Vec velocity = target.getVelocity();
		if (legacy && type == EntityKnockbackEvent.KnockbackType.ATTACK) {
			// For legacy versions, extra knockback is added directly on top of the original velocity
			target.setVelocity(velocity.add(
					-values.horizontalModifier().x(),
					values.vertical(),
					-values.horizontalModifier().z()
			));
		} else {
			// For modern versions and legacy non-attack knockback, the velocity is first divided by 2
			target.setVelocity(new Vec(
					velocity.x() / 2d - values.horizontalModifier().x(),
					target.isOnGround() ? Math.min(values.verticalLimit(), velocity.y() / 2d + values.vertical()) : velocity.y(),
					velocity.z() / 2d - values.horizontalModifier().z()
			));
		}
		
		if (values.animationType() == EntityKnockbackEvent.AnimationType.DIRECTIONAL) {
			// Send player a packet with its hurt direction
			if (target instanceof Player player) {
				sendDirectionalEvent(player, dx, dz);
			}
		}
		
		return true;
	}
	
	protected void sendDirectionalEvent(Player player, double dx, double dz) {
		float hurtDir = (float) (Math.toDegrees(Math.atan2(dz, dx)) - player.getPosition().yaw());
		player.sendPacket(new HitAnimationPacket(player.getEntityId(), hurtDir));
	}
}
