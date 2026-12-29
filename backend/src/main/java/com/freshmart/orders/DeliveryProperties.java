package com.freshmart.orders;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;

/** Shop location and distance pricing. No shop coordinates configured = distance delivery is off (pincode zones still work). Not secrets, but business-private: keep them in the environment. */
@ConfigurationProperties("app.delivery")
public record DeliveryProperties(BigDecimal shopLat, BigDecimal shopLon,
                                 @DefaultValue("3") BigDecimal freeKm,
                                 @DefaultValue("10") BigDecimal perKm,
                                 @DefaultValue("10") BigDecimal maxKm,
                                 @DefaultValue("0") BigDecimal minOrder) {}
