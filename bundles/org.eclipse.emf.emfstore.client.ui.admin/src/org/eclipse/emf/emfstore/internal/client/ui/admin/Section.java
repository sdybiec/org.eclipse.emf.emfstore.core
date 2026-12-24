/*******************************************************************************
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors: see the git history
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.ui.admin;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.layout.TableColumnLayout;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.ColumnWeightData;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.TabFolder;
import org.eclipse.swt.widgets.TabItem;

/** A tab with a table of what the server answers for a path. */
class Section {

	private static final int MINIMUM_WIDTH = 60;

	private final Composite area;
	private final TableViewer table;
	private final TableColumnLayout layout = new TableColumnLayout();
	private Button button;

	/**
	 * Creates a tab.
	 *
	 * @param folder where to create it
	 * @param title its title
	 */
	Section(TabFolder folder, String title) {
		area = new Composite(folder, SWT.NONE);
		GridLayoutFactory.fillDefaults().numColumns(2).applyTo(area);
		final TabItem tab = new TabItem(folder, SWT.NONE);
		tab.setText(title);
		tab.setControl(area);
		final Composite container = new Composite(area, SWT.NONE);
		container.setLayout(layout);
		GridDataFactory.fillDefaults().grab(true, true).applyTo(container);
		table = new TableViewer(container, SWT.SINGLE | SWT.FULL_SELECTION | SWT.H_SCROLL | SWT.V_SCROLL);
		table.setContentProvider(ArrayContentProvider.getInstance());
		table.getTable().setHeaderVisible(true);
		table.getTable().setLinesVisible(true);
	}

	/**
	 * Adds a column.
	 *
	 * @param title its title
	 * @param name the name of the value in the answer
	 * @param weight its width, compared to the other columns
	 * @return this
	 */
	Section column(String title, final String name, int weight) {
		final TableViewerColumn column = new TableViewerColumn(table, SWT.NONE);
		column.getColumn().setText(title);
		column.setLabelProvider(new ColumnLabelProvider() {
			@Override
			public String getText(Object element) {
				return Values.format(name, ((Map<?, ?>) element).get(name));
			}
		});
		layout.setColumnData(column.getColumn(), new ColumnWeightData(weight, MINIMUM_WIDTH, true));
		return this;
	}

	/**
	 * Adds a button that does something with the selected row.
	 *
	 * @param text its text
	 * @param action what it does
	 * @return this
	 */
	Section button(String text, final Consumer<Map<?, ?>> action) {
		button = new Button(area, SWT.PUSH);
		button.setText(text);
		button.setEnabled(false);
		GridDataFactory.fillDefaults().align(SWT.FILL, SWT.BEGINNING).applyTo(button);
		button.addSelectionListener(new SelectionAdapter() {
			@Override
			public void widgetSelected(SelectionEvent event) {
				action.accept(getSelected());
			}
		});
		table.addSelectionChangedListener(event -> button.setEnabled(getSelected() != null));
		return this;
	}

	private Map<?, ?> getSelected() {
		return (Map<?, ?>) ((IStructuredSelection) table.getSelection()).getFirstElement();
	}

	/**
	 * Shows rows.
	 *
	 * @param rows the rows
	 */
	void show(List<?> rows) {
		// rows are equal if all their values are, so an unchanged row stays selected
		final IStructuredSelection selection = (IStructuredSelection) table.getSelection();
		table.setInput(rows);
		table.setSelection(selection);
		if (button != null) {
			button.setEnabled(getSelected() != null);
		}
	}
}
