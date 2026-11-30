/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty.model;

import android.content.ComponentName;
import android.graphics.drawable.Drawable;

import com.nothing.thirdparty.manager.GlyphTouchButtonManager.ActiveToy;

public class GlyphToyInfo {
    private final ComponentName mComponent;
    private final String mTitle;
    private final Drawable mIcon;
    private final Drawable mPreviewDrawable;
    private final String mSummary;
    private final boolean mLongpressSupport;
    private final boolean mAodSupport;
    private boolean mIsActive;
    private boolean mIsSelected;

    public GlyphToyInfo(ComponentName component, String title, Drawable icon, Drawable previewDrawable,
                        String summary, boolean longpressSupport, boolean aodSupport) {
        mComponent = component;
        mTitle = title;
        mIcon = icon;
        mPreviewDrawable = previewDrawable;
        mSummary = summary;
        mLongpressSupport = longpressSupport;
        mAodSupport = aodSupport;
        mIsActive = false;
        mIsSelected = false;
    }

    public GlyphToyInfo(ComponentName component, String title, Drawable icon, String summary,
                        boolean longpressSupport, boolean aodSupport) {
        this(component, title, icon, null, summary, longpressSupport, aodSupport);
    }

    public ComponentName getComponent() {
        return mComponent;
    }

    public String getPackageName() {
        return mComponent.getPackageName();
    }

    public String getServiceName() {
        return mComponent.getClassName();
    }

    public String getTitle() {
        return mTitle;
    }

    public Drawable getIcon() {
        return mIcon;
    }

    public Drawable getPreviewDrawable() {
        return mPreviewDrawable;
    }

    public boolean hasPreviewDrawable() {
        return mPreviewDrawable != null;
    }

    public String getSummary() {
        return mSummary;
    }

    public boolean hasLongpressSupport() {
        return mLongpressSupport;
    }

    public boolean hasLongpress() {
        return mLongpressSupport;
    }

    public boolean hasAodSupport() {
        return mAodSupport;
    }

    public boolean isActive() {
        return mIsActive;
    }

    public void setActive(boolean active) {
        mIsActive = active;
    }

    public boolean isSelected() {
        return mIsSelected;
    }

    public void setSelected(boolean selected) {
        mIsSelected = selected;
    }

    public ActiveToy toActiveToy() {
        return new ActiveToy(0, getPackageName(), getServiceName(), 0, 0, mLongpressSupport);
    }
}
