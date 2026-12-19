// SPDX-License-Identifier: Apache-2.0
package com.guicedee.webservices.services;

import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.webservices.WSContext;

/** Shuts down the CXF bus and clears {@link WSContext} so a restarted context publishes only its own endpoints. */
public class WebServicePreDestroy implements IGuicePreDestroy<WebServicePreDestroy> {
    @Override
    public void onDestroy() {
        WSContext.reset();
    }

    @Override
    public Integer sortOrder() {
        return Integer.MIN_VALUE + 600;
    }
}
