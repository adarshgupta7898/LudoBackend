package com.ludo.backend.identity;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProviderIdentityRepository extends JpaRepository<ProviderIdentity, String> {
	Optional<ProviderIdentity> findByProviderAndProviderSubject(ProviderType provider, String providerSubject);
	Optional<ProviderIdentity> findByProviderAndDeviceBindingHash(ProviderType provider, byte[] deviceBindingHash);
}
