/**
 */
package org.eclipse.emf.emfstore.bowling;

import org.eclipse.emf.ecore.EObject;

/**
 * <!-- begin-user-doc -->
 * A representation of the model object '<em><b>Regatta Key</b></em>'.
 * <!-- end-user-doc -->
 *
 * <p>
 * The following features are supported:
 * </p>
 * <ul>
 *   <li>{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getRegattaId <em>Regatta Id</em>}</li>
 *   <li>{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getYear <em>Year</em>}</li>
 *   <li>{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getMonth <em>Month</em>}</li>
 *   <li>{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getDay <em>Day</em>}</li>
 * </ul>
 *
 * @see org.eclipse.emf.emfstore.bowling.BowlingPackage#getRegattaKey()
 * @model
 * @generated
 */
public interface RegattaKey extends EObject {
	/**
	 * Returns the value of the '<em><b>Regatta Id</b></em>' attribute.
	 * <!-- begin-user-doc -->
	 * <p>
	 * If the meaning of the '<em>Regatta Id</em>' attribute isn't clear,
	 * there really should be more of a description here...
	 * </p>
	 * <!-- end-user-doc -->
	 * @return the value of the '<em>Regatta Id</em>' attribute.
	 * @see #setRegattaId(String)
	 * @see org.eclipse.emf.emfstore.bowling.BowlingPackage#getRegattaKey_RegattaId()
	 * @model
	 * @generated
	 */
	String getRegattaId();

	/**
	 * Sets the value of the '{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getRegattaId <em>Regatta Id</em>}' attribute.
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @param value the new value of the '<em>Regatta Id</em>' attribute.
	 * @see #getRegattaId()
	 * @generated
	 */
	void setRegattaId(String value);

	/**
	 * Returns the value of the '<em><b>Year</b></em>' attribute.
	 * <!-- begin-user-doc -->
	 * <p>
	 * If the meaning of the '<em>Year</em>' attribute isn't clear,
	 * there really should be more of a description here...
	 * </p>
	 * <!-- end-user-doc -->
	 * @return the value of the '<em>Year</em>' attribute.
	 * @see #setYear(int)
	 * @see org.eclipse.emf.emfstore.bowling.BowlingPackage#getRegattaKey_Year()
	 * @model
	 * @generated
	 */
	int getYear();

	/**
	 * Sets the value of the '{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getYear <em>Year</em>}' attribute.
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @param value the new value of the '<em>Year</em>' attribute.
	 * @see #getYear()
	 * @generated
	 */
	void setYear(int value);

	/**
	 * Returns the value of the '<em><b>Month</b></em>' attribute.
	 * <!-- begin-user-doc -->
	 * <p>
	 * If the meaning of the '<em>Month</em>' attribute isn't clear,
	 * there really should be more of a description here...
	 * </p>
	 * <!-- end-user-doc -->
	 * @return the value of the '<em>Month</em>' attribute.
	 * @see #setMonth(int)
	 * @see org.eclipse.emf.emfstore.bowling.BowlingPackage#getRegattaKey_Month()
	 * @model
	 * @generated
	 */
	int getMonth();

	/**
	 * Sets the value of the '{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getMonth <em>Month</em>}' attribute.
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @param value the new value of the '<em>Month</em>' attribute.
	 * @see #getMonth()
	 * @generated
	 */
	void setMonth(int value);

	/**
	 * Returns the value of the '<em><b>Day</b></em>' attribute.
	 * <!-- begin-user-doc -->
	 * <p>
	 * If the meaning of the '<em>Day</em>' attribute isn't clear,
	 * there really should be more of a description here...
	 * </p>
	 * <!-- end-user-doc -->
	 * @return the value of the '<em>Day</em>' attribute.
	 * @see #setDay(int)
	 * @see org.eclipse.emf.emfstore.bowling.BowlingPackage#getRegattaKey_Day()
	 * @model
	 * @generated
	 */
	int getDay();

	/**
	 * Sets the value of the '{@link org.eclipse.emf.emfstore.bowling.RegattaKey#getDay <em>Day</em>}' attribute.
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @param value the new value of the '<em>Day</em>' attribute.
	 * @see #getDay()
	 * @generated
	 */
	void setDay(int value);

	/**
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @model kind="operation"
	 * @generated
	 */
	boolean isFullySpecified();

	/**
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @model kind="operation"
	 * @generated
	 */
	String getId();

	/**
	 * <!-- begin-user-doc -->
	 * <!-- end-user-doc -->
	 * @model
	 * @generated
	 */
	String toRegattaNameString();

} // RegattaKey
